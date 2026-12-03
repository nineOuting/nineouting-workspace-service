package com.nineouting.backend.workspace.service;

import com.nineouting.backend.common.client.UserClient;
import com.nineouting.backend.common.client.UserSummary;
import com.nineouting.backend.workspace.domain.WorkspaceMember;
import com.nineouting.backend.workspace.dto.InviteMemberPreview;
import com.nineouting.backend.workspace.dto.InviteWorkspaceSummary;
import com.nineouting.backend.workspace.repository.FolderRepository;
import com.nineouting.backend.workspace.repository.WorkspaceMemberRepository;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * SCRUM-480. 초대 정보(링크 초대·메일 초대)에 함께 보낼 워크스페이스 요약.
 * 토큰을 가진 로그인 사용자에게만 보인다. 로그인 전 미리보기(/preview)에는 넣지 않는다.
 */
@Service
@RequiredArgsConstructor
public class InviteSummaryService {

    /** 디자인 InviteAcceptPage_Fix: 사진 4개 + "+N" */
    static final int PREVIEW_SIZE = 4;

    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final FolderRepository folderRepository;
    private final UserClient userClient;

    public InviteWorkspaceSummary summarize(Long workspaceId) {
        // 멤버 목록 API와 같은 순서(먼저 들어온 순). 소유자가 대개 첫째다
        List<WorkspaceMember> previews = workspaceMemberRepository.findTop4ByWorkspaceIdOrderByJoinedAtAsc(workspaceId);
        Map<Long, UserSummary> users = previews.isEmpty() ? Map.of()
                : userClient.findUsers(previews.stream().map(WorkspaceMember::getUserId).toList(), workspaceId);
        List<InviteMemberPreview> memberPreviews = previews.stream().map(member -> {
            UserSummary user = users.get(member.getUserId());
            return new InviteMemberPreview(member.getUserId(), user == null ? null : user.name(),
                    user == null ? null : user.profileImageUrl());
        }).toList();
        // Folder는 삭제된 폴더(deleted_at)를 빼고 센다
        return new InviteWorkspaceSummary(workspaceMemberRepository.countByWorkspaceId(workspaceId),
                folderRepository.countByWorkspaceId(workspaceId), memberPreviews);
    }
}
