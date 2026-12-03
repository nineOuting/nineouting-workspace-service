package com.nineouting.backend.workspace.dto;

import java.util.List;

/**
 * REQ-127. 초대 링크를 연 사람에게 보여 줄 정보.
 *
 * @param emailMatches   로그인한 계정의 이메일이 초대받은 이메일과 같은지 (다르면 수락할 수 없다)
 * @param member         이미 워크스페이스 멤버인지
 * @param memberCount    워크스페이스 멤버 수 (SCRUM-480)
 * @param folderCount    프로젝트 폴더 수, 삭제된 폴더 제외 (SCRUM-480)
 * @param memberPreviews 먼저 들어온 순 최대 4명 (SCRUM-480)
 */
public record EmailInvitationInfoResponse(Long workspaceId, String workspaceName, String email, String inviterName,
                                          boolean emailMatches, boolean member,
                                          long memberCount, long folderCount, List<InviteMemberPreview> memberPreviews) {

    public EmailInvitationInfoResponse(Long workspaceId, String workspaceName, String email, String inviterName,
                                       boolean emailMatches, boolean member, InviteWorkspaceSummary summary) {
        this(workspaceId, workspaceName, email, inviterName, emailMatches, member, summary.memberCount(),
                summary.folderCount(), summary.memberPreviews());
    }
}
