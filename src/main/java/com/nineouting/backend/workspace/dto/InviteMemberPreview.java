package com.nineouting.backend.workspace.dto;

/**
 * 초대 참여 확인 창의 멤버 사진 한 명 (SCRUM-480).
 *
 * @param name            user-service에서 찾지 못하면 null
 * @param profileImageUrl 사진이 없으면 null
 */
public record InviteMemberPreview(Long userId, String name, String profileImageUrl) {
}
