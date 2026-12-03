package com.nineouting.backend.workspace.dto;

import java.util.List;

/**
 * 초대 링크로 들어온 사용자에게 보여 줄 정보 (REQ-015).
 *
 * @param inviterName    링크를 마지막으로 발급한 소유자 이름 (MSG-059). 찾지 못하면 null
 * @param myStatus       MEMBER(이미 멤버) / PENDING(승인 대기 중) / REJECTED(거절됨, 다시 요청 가능) / NONE(요청 가능)
 * @param memberCount    워크스페이스 멤버 수 (SCRUM-480)
 * @param folderCount    프로젝트 폴더 수, 삭제된 폴더 제외 (SCRUM-480)
 * @param memberPreviews 먼저 들어온 순 최대 4명 (SCRUM-480)
 */
public record InviteInfoResponse(Long workspaceId, String workspaceName, String inviterName, String myStatus,
                                 long memberCount, long folderCount, List<InviteMemberPreview> memberPreviews) {

    public InviteInfoResponse(Long workspaceId, String workspaceName, String inviterName, String myStatus,
                              InviteWorkspaceSummary summary) {
        this(workspaceId, workspaceName, inviterName, myStatus, summary.memberCount(), summary.folderCount(),
                summary.memberPreviews());
    }
}
