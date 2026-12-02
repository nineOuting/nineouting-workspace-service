package com.nineouting.backend.workspace.service;

import com.nineouting.backend.common.client.UserClient;
import com.nineouting.backend.common.client.UserSummary;
import com.nineouting.backend.common.web.error.BusinessException;
import com.nineouting.backend.common.web.error.CommonErrorCode;
import com.nineouting.backend.workspace.domain.Folder;
import com.nineouting.backend.workspace.domain.FolderMember;
import com.nineouting.backend.workspace.domain.FolderRecord;
import com.nineouting.backend.workspace.domain.FolderVisit;
import com.nineouting.backend.workspace.domain.Workspace;
import com.nineouting.backend.workspace.domain.WorkspaceMember;
import com.nineouting.backend.workspace.dto.FolderDetailResponse;
import com.nineouting.backend.workspace.dto.FolderDetailResponse.PathItem;
import com.nineouting.backend.workspace.dto.FolderMemberResponse;
import com.nineouting.backend.workspace.dto.FolderNode;
import com.nineouting.backend.workspace.dto.RecentFolderResponse;
import com.nineouting.backend.workspace.error.WorkspaceErrorCode;
import com.nineouting.backend.workspace.repository.FolderMemberRepository;
import com.nineouting.backend.workspace.repository.FolderRecordRepository;
import com.nineouting.backend.workspace.repository.FolderRepository;
import com.nineouting.backend.workspace.repository.FolderVisitRepository;
import com.nineouting.backend.workspace.repository.WorkspaceRepository;
import com.nineouting.backend.workspace.service.FolderAccess.Snapshot;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 프로젝트 폴더·하위 폴더 (REQ-037~047, 058), 최근 프로젝트 (REQ-024, 레거시).
 */
@Service
@RequiredArgsConstructor
public class FolderService {

    private static final int RECENT_FOLDER_LIMIT = 10;
    /** REQ-202 프로젝트 색 가짓수 */
    private static final int FOLDER_COLORS = 8;
    /** 접근 권한을 잃은 폴더를 걸러내고도 10개를 채울 수 있게 넉넉히 읽는다. */
    private static final int RECENT_VISIT_READ = 30;
    private static final Comparator<Folder> FOLDER_ORDER = Comparator
            .comparing((Folder folder) -> !folder.isDefaultFolder())
            .thenComparing(Folder::getCreatedAt)
            .thenComparing(Folder::getId);

    private final FolderRepository folderRepository;
    private final FolderRecordRepository folderRecordRepository;
    private final FolderMemberRepository folderMemberRepository;
    private final FolderVisitRepository folderVisitRepository;
    private final WorkspaceRepository workspaceRepository;
    private final FolderAccess folderAccess;
    private final UserClient userClient;
    private final Clock clock;

    /**
     * REQ-037. 워크스페이스의 모든 폴더, 기본 폴더가 맨 위. 들어갈 수 없는 폴더도 보이고 accessible=false다
     * (2026-11-24 QA: 권한 없는 폴더도 목록에 보이고, 누르면 "이 폴더는 볼 수 없어요" 안내). 하위 폴더는 들어갈 수 있는 것만.
     */
    @Transactional(readOnly = true)
    public List<FolderNode> list(Long workspaceId, Long userId) {
        return list(workspaceId, userId, false);
    }

    /**
     * includeDeleted면 쓰레기통에 있는 폴더도 만든 순서 자리에 deleted=true로 넣는다 (2026-12-02 피그마 3848:116153).
     * 누르면 폴더 화면이 "삭제된 폴더예요"를 보여 준다. 들어갈 수 없는 폴더처럼 이름만 보이므로 멤버 누구에게나 준다
     */
    public List<FolderNode> list(Long workspaceId, Long userId, boolean includeDeleted) {
        List<FolderNode> active = listActive(workspaceId, userId);
        if (!includeDeleted) {
            return active;
        }
        List<FolderNode> nodes = new ArrayList<>(active);
        folderRecordRepository.findByWorkspaceIdAndDeletedAtIsNotNullAndParentIdIsNullOrderByDeletedAtDescIdDesc(workspaceId)
                .forEach(folder -> nodes.add(new FolderNode(folder.getId(), folder.getName(), false,
                        folder.getOwnerUserId(), true, List.of(), folder.getColor(), true)));
        // 폴더 번호는 만든 순서다. 기본 폴더가 맨 위
        nodes.sort(Comparator.comparing((FolderNode node) -> !node.isDefault()).thenComparing(FolderNode::folderId));
        return nodes;
    }

    private List<FolderNode> listActive(Long workspaceId, Long userId) {
        folderAccess.requireMember(workspaceId, userId);
        Snapshot snapshot = folderAccess.snapshot(workspaceId);
        List<FolderNode> nodes = new ArrayList<>();
        for (Folder top : snapshot.folders().stream().filter(Folder::isTopLevel).sorted(FOLDER_ORDER).toList()) {
            List<FolderNode> children = snapshot.folders().stream()
                    .filter(child -> top.getId().equals(child.getParentId()))
                    .filter(child -> snapshot.canAccess(child, userId))
                    .sorted(FOLDER_ORDER)
                    .map(child -> node(child, true, List.of()))
                    .toList();
            nodes.add(node(top, snapshot.canAccess(top, userId), children));
        }
        return nodes;
    }

    /**
     * REQ-039~040, 046~047. 워크스페이스 멤버 누구나, 이름은 워크스페이스 안에서 겹칠 수 없다.
     * 폴더 안에 폴더는 만들 수 없다 (2026-10-26 기획서 REQ-040). 예전 하위 폴더 구조(parentId)는 읽기만 남겨 둔다.
     */
    @Transactional
    public FolderNode create(Long workspaceId, Long userId, String name, Long parentId) {
        folderAccess.requireMember(workspaceId, userId);
        if (parentId != null) {
            throw new BusinessException(WorkspaceErrorCode.FOLDER_DEPTH_EXCEEDED);
        }
        // REQ-202 새 폴더 색은 워크스페이스 폴더 수대로 돌려 가며 정한다
        int color = (int) (folderRepository.countByWorkspaceId(workspaceId) % FOLDER_COLORS);
        Folder folder = saveWithUniqueName(Folder.create(workspaceId, null, name, userId, color));
        return node(folder, true, List.of());
    }

    /** REQ-202 프로젝트 색 바꾸기. 프로젝트 소유자와 워크스페이스 소유자 */
    @Transactional
    public FolderNode changeColor(Long folderId, Long userId, int color) {
        Folder folder = folderAccess.requireOwnerOrWorkspaceOwner(folderId, userId);
        folder.changeColor(color);
        return node(folder, true, List.of());
    }

    /** REQ-038. 열 때마다 최근 방문으로 기록한다 (REQ-024, 레거시). */
    @Transactional
    public FolderDetailResponse open(Long folderId, Long userId) {
        rejectIfTrashed(folderId, userId);
        Folder folder = folderAccess.requireAccess(folderId, userId);
        folderVisitRepository.findByUserIdAndFolderId(userId, folderId).ifPresentOrElse(
                visit -> visit.touch(now()),
                () -> folderVisitRepository.save(new FolderVisit(userId, folderId, now())));

        List<PathItem> path = new ArrayList<>();
        if (folder.getParentId() != null) {
            Folder parent = folderAccess.requireFolder(folder.getParentId());
            path.add(new PathItem(parent.getId(), parent.getName(), folderAccess.canAccess(parent, userId)));
        }
        path.add(new PathItem(folder.getId(), folder.getName(), true));
        return new FolderDetailResponse(folder.getId(), folder.getWorkspaceId(), folder.getParentId(), folder.getName(),
                folder.isDefaultFolder(), folder.getOwnerUserId(), folder.isOwnedBy(userId), path, folder.getColor());
    }

    /**
     * 폴더 소유자나 워크스페이스 소유자 (2026-11-16 결정). 기본 폴더는 소유자가 없어 워크스페이스 소유자가 바꾼다 (REQ-044).
     */
    @Transactional
    public FolderNode rename(Long folderId, Long userId, String name) {
        Folder folder = folderAccess.requireFolder(folderId);
        // 2026-11-25 (피그마 04 프로젝트 코멘트, 사용자 결정): 이름도 색, 삭제처럼 프로젝트 소유자와 워크스페이스 소유자.
        // 소유자가 없는 기본 폴더는 워크스페이스 소유자
        if (folder.isDefaultFolder()) {
            folderAccess.requireWorkspaceOwner(folder.getWorkspaceId(), userId);
        } else {
            folderAccess.requireOwnerOrWorkspaceOwner(folderId, userId);
        }
        folder.rename(name);
        saveWithUniqueName(folder);
        return node(folder, true, List.of());
    }

    /**
     * REQ-058. 폴더 소유자나 워크스페이스 소유자 (2026-11-16 결정). 바로 지우지 않고 쓰레기통으로 옮긴다 (REQ-143, 2026-10-28). 예전 하위 폴더도 함께.
     * 안의 회의·회의록은 폴더 권한 확인에서 막혀 보이지 않고, 영구 삭제할 때 지운다 ({@link TrashService}).
     */
    @Transactional
    public void delete(Long folderId, Long userId) {
        Folder folder = folderAccess.requireFolder(folderId);
        if (folder.isDefaultFolder()) {
            throw new BusinessException(WorkspaceErrorCode.DEFAULT_FOLDER_UNDELETABLE);
        }
        folderAccess.requireOwnerOrWorkspaceOwner(folderId, userId);
        List<Folder> targets = new ArrayList<>(folderRepository.findByParentId(folderId));
        targets.add(folder);
        LocalDateTime now = now();
        targets.forEach(target -> target.moveToTrash(now, userId));
    }

    /** REQ-041. 들어갈 수 있는 사람 전체. 상위 폴더 멤버라서 들어오는 사람은 inherited. */
    // 트랜잭션을 두지 않는다. 조회마다 연결을 잡았다 바로 돌려줘서, 다른 서비스를 기다리는 동안 연결을 쥐지 않는다
    // (NOT_SUPPORTED는 첫 조회의 연결을 메서드 끝까지 쥔다. 2026-11-26 부하 시험, RemoteCallConnectionTest)
    public List<FolderMemberResponse> members(Long folderId, Long userId) {
        Folder folder = folderAccess.requireAccess(folderId, userId);
        Snapshot snapshot = folderAccess.snapshot(folder.getWorkspaceId());
        Set<Long> direct = new LinkedHashSet<>();
        if (folder.isDefaultFolder()) {
            direct.addAll(snapshot.workspaceMembers());
        } else {
            if (folder.getOwnerUserId() != null) {
                direct.add(folder.getOwnerUserId());
            }
            snapshot.invited().getOrDefault(folderId, List.of()).forEach(member -> direct.add(member.getUserId()));
        }
        Set<Long> all = snapshot.accessors(folder);
        Map<Long, UserSummary> users = userClient.findUsers(all, folder.getWorkspaceId());
        return all.stream().map(memberId -> {
            UserSummary user = users.get(memberId);
            return new FolderMemberResponse(memberId, user == null ? null : user.name(),
                    user == null ? null : user.email(), user == null ? null : user.profileImageUrl(),
                    folder.isOwnedBy(memberId), !direct.contains(memberId));
        }).toList();
    }

    /** REQ-041. 폴더 소유자나 워크스페이스 소유자 (2026-11-16 결정), 같은 워크스페이스 멤버만 초대할 수 있다. */
    @Transactional
    public void invite(Long folderId, Long ownerUserId, Long targetUserId) {
        Folder folder = folderAccess.requireOwnerOrWorkspaceOwner(folderId, ownerUserId);
        if (!folderAccess.snapshot(folder.getWorkspaceId()).workspaceMembers().contains(targetUserId)) {
            throw new BusinessException(CommonErrorCode.INVALID_INPUT, "같은 워크스페이스 멤버만 초대할 수 있습니다");
        }
        if (folder.isOwnedBy(targetUserId) || folderMemberRepository.existsByFolderIdAndUserId(folderId, targetUserId)) {
            throw new BusinessException(WorkspaceErrorCode.ALREADY_FOLDER_MEMBER);
        }
        folderMemberRepository.save(new FolderMember(folderId, targetUserId, now()));
    }

    /**
     * REQ-042. 폴더 소유자나 워크스페이스 소유자 (2026-11-16 결정).
     * "모든 폴더" 권한이나 워크스페이스 소유자라서 들어오는 사람은 여기서 내보낼 수 없다.
     */
    @Transactional
    public void removeMember(Long folderId, Long ownerUserId, Long targetUserId) {
        folderAccess.requireOwnerOrWorkspaceOwner(folderId, ownerUserId);
        FolderMember member = folderMemberRepository.findByFolderIdAndUserId(folderId, targetUserId)
                .orElseThrow(() -> new BusinessException(WorkspaceErrorCode.NOT_FOLDER_MEMBER));
        folderMemberRepository.delete(member);
    }

    /**
     * REQ-139. 초대받아 들어온 폴더에서 나간다. 폴더 소유자는 먼저 양도해야 한다 (REQ-043, MSG-045).
     * 기본 폴더와, 워크스페이스 소유자이거나 폴더 접근 권한이 "모든 폴더"라서 들어오는 폴더는 나갈 수 없다.
     */
    @Transactional
    public void leave(Long folderId, Long userId) {
        Folder folder = folderAccess.requireAccess(folderId, userId);
        if (folder.isDefaultFolder()) {
            throw new BusinessException(WorkspaceErrorCode.DEFAULT_FOLDER_UNLEAVABLE);
        }
        if (folderAccess.snapshot(folder.getWorkspaceId()).allFolderMembers().contains(userId)) {
            throw new BusinessException(WorkspaceErrorCode.ALL_FOLDER_ACCESS_UNLEAVABLE);
        }
        if (folder.isOwnedBy(userId)) {
            throw new BusinessException(WorkspaceErrorCode.FOLDER_OWNER_CANNOT_LEAVE);
        }
        FolderMember member = folderMemberRepository.findByFolderIdAndUserId(folderId, userId)
                .orElseThrow(() -> new BusinessException(WorkspaceErrorCode.NOT_FOLDER_MEMBER));
        folderMemberRepository.delete(member);
    }

    /** REQ-043. 초대된 폴더 멤버에게만 넘길 수 있고, 넘긴 사람은 일반 폴더 멤버로 남는다. */
    @Transactional
    public void transferOwner(Long folderId, Long ownerUserId, Long targetUserId) {
        Folder folder = folderAccess.requireOwner(folderId, ownerUserId);
        FolderMember target = folderMemberRepository.findByFolderIdAndUserId(folderId, targetUserId)
                .orElseThrow(() -> new BusinessException(WorkspaceErrorCode.NOT_FOLDER_MEMBER));
        folderMemberRepository.delete(target);
        folderMemberRepository.save(new FolderMember(folderId, ownerUserId, now()));
        folder.transferOwner(targetUserId);
    }

    /** REQ-024 (레거시). 지금도 들어갈 수 있는 폴더만, 최근 방문 순. */
    @Transactional(readOnly = true)
    public List<RecentFolderResponse> recent(Long userId) {
        List<FolderVisit> visits = folderVisitRepository.findByUserIdOrderByVisitedAtDesc(userId, PageRequest.of(0, RECENT_VISIT_READ));
        Map<Long, Folder> folders = new HashMap<>();
        folderRepository.findAllById(visits.stream().map(FolderVisit::getFolderId).toList())
                .forEach(folder -> folders.put(folder.getId(), folder));
        Map<Long, Workspace> workspaces = new HashMap<>();
        workspaceRepository.findAllById(folders.values().stream().map(Folder::getWorkspaceId).distinct().toList())
                .forEach(workspace -> workspaces.put(workspace.getId(), workspace));
        return visits.stream()
                .filter(visit -> folders.containsKey(visit.getFolderId()))
                .filter(visit -> folderAccess.canAccess(folders.get(visit.getFolderId()), userId))
                .limit(RECENT_FOLDER_LIMIT)
                .map(visit -> {
                    Folder folder = folders.get(visit.getFolderId());
                    Workspace workspace = workspaces.get(folder.getWorkspaceId());
                    return new RecentFolderResponse(folder.getId(), folder.getName(), workspace.getId(),
                            workspace.getName(), visit.getVisitedAt());
                })
                .toList();
    }

    private Folder saveWithUniqueName(Folder folder) {
        try {
            return folderRepository.saveAndFlush(folder);
        } catch (DataIntegrityViolationException e) {
            throw new BusinessException(WorkspaceErrorCode.FOLDER_NAME_DUPLICATED);
        }
    }

    /**
     * REQ-206 MSG-148 쓰레기통에 있는 폴더 링크: 워크스페이스 멤버에게 "삭제된 폴더예요".
     * 지운 사람과 워크스페이스 소유자는 복구할 수 있어 [삭제 목록 보기]를 띄운다 (쓰레기통 권한과 같음)
     */
    private void rejectIfTrashed(Long folderId, Long userId) {
        FolderRecord trashed = folderRecordRepository.findById(folderId)
                .filter(FolderRecord::isTrashed)
                .orElse(null);
        if (trashed == null) {
            return;
        }
        if (trashed.getParentId() != null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND);
        }
        WorkspaceMember member = folderAccess.requireMember(trashed.getWorkspaceId(), userId);
        boolean restorable = member.isOwner() || userId.equals(trashed.getDeletedByUserId());
        throw new BusinessException(restorable ? WorkspaceErrorCode.FOLDER_DELETED_RESTORABLE : WorkspaceErrorCode.FOLDER_DELETED);
    }

    private static FolderNode node(Folder folder, boolean accessible, List<FolderNode> children) {
        return new FolderNode(folder.getId(), folder.getName(), folder.isDefaultFolder(), folder.getOwnerUserId(),
                accessible, children, folder.getColor());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
