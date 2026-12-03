package com.nineouting.backend.workspace.dto;

import java.util.List;

/**
 * 초대 참여 확인 창의 "멤버 N명 · 프로젝트 폴더 N개"와 멤버 사진 (SCRUM-480, 디자인 InviteAcceptPage_Fix).
 * 초대받은 사람은 아직 멤버가 아니라 멤버 목록 API를 쓸 수 없어서, 초대 정보에 함께 담는다.
 *
 * @param memberCount    워크스페이스 멤버 수
 * @param folderCount    워크스페이스의 프로젝트 폴더 수 (삭제된 폴더 제외)
 * @param memberPreviews 먼저 들어온 순으로 최대 {@code InviteSummaryService.PREVIEW_SIZE}명
 */
public record InviteWorkspaceSummary(long memberCount, long folderCount, List<InviteMemberPreview> memberPreviews) {
}
