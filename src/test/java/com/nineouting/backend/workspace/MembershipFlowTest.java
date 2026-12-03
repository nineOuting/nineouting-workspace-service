package com.nineouting.backend.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class MembershipFlowTest extends ApiTestSupport {

    @Test
    void 워크스페이스를_만들면_소유자가_되고_기본_폴더가_생긴다() throws Exception {
        Long workspaceOwner = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);

        call(workspaceOwner, getRequest("/api/workspaces"), null)
                .andExpect(jsonPath("$.data[0].workspaceId").value(workspaceId))
                .andExpect(jsonPath("$.data[0].myRole").value("OWNER"))
                .andExpect(jsonPath("$.data[0].lastVisited").value(true));
        call(workspaceOwner, getRequest("/api/workspaces/" + workspaceId + "/folders"), null)
                .andExpect(jsonPath("$.data[0].name").value("기본 폴더"))
                .andExpect(jsonPath("$.data[0].isDefault").value(true));
    }

    @Test
    void 관리자는_사용자를_일반_멤버로_넣고_이미_멤버면_그대로_둔다() throws Exception {
        // REQ-218 admin-service가 부른다
        Long owner = newUser();
        Long user = newUser();
        Long workspaceId = createWorkspace(owner);
        String path = "/internal/admin/workspaces/" + workspaceId + "/members";

        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":%d}".formatted(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.added").value(true));
        call(user, get("/api/workspaces/" + workspaceId), null).andExpect(status().isOk());
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":%d}".formatted(owner)))
                .andExpect(jsonPath("$.data.added").value(false));

        // 없는 워크스페이스, 없는 사용자
        mockMvc.perform(post("/internal/admin/workspaces/999999/members").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":%d}".formatted(user)))
                .andExpect(status().isNotFound());
        given(userClient.findUsers(anyCollection())).willReturn(Map.of());
        mockMvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"userId\":%d}".formatted(newUser())))
                .andExpect(status().isNotFound());
    }

    @Test
    void 소유자만_워크스페이스_이름과_설명을_바꾼다() throws Exception {
        Long owner = newUser();
        Long member = newUser();
        Long workspaceId = createWorkspace(owner);
        join(workspaceId, owner, member);
        String path = "/api/workspaces/" + workspaceId;

        call(member, patchRequest(path), "{\"name\":\"멤버가 바꾼 이름\"}").andExpect(status().isForbidden());
        call(owner, patchRequest(path), "{\"name\":\"  \"}").andExpect(status().isBadRequest());
        call(owner, patchRequest(path), "{\"name\":\"" + "가".repeat(51) + "\"}").andExpect(status().isBadRequest());
        call(owner, patchRequest(path), "{\"name\":\"새 이름\",\"description\":\"" + "가".repeat(101) + "\"}")
                .andExpect(status().isBadRequest());
        call(owner, patchRequest(path), "{\"name\":\"  새 이름  \",\"description\":\" 팀 회의 모음 \"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("새 이름"))
                .andExpect(jsonPath("$.data.description").value("팀 회의 모음"));
        call(member, getRequest(path), null)
                .andExpect(jsonPath("$.data.name").value("새 이름"))
                .andExpect(jsonPath("$.data.description").value("팀 회의 모음"));
        // 설명을 보내지 않으면 빈 설명이 된다
        call(owner, patchRequest(path), "{\"name\":\"새 이름\"}").andExpect(jsonPath("$.data.description").value(""));
    }

    @Test
    void 이메일로_초대받은_계정은_승인_없이_바로_들어오고_다른_계정은_수락할_수_없다() throws Exception {
        Long owner = newUser();
        Long member = newUser();
        Long invitee = newUser();
        Long workspaceId = createWorkspace(owner);
        join(workspaceId, owner, member);
        String path = "/api/workspaces/" + workspaceId + "/invitations";
        String body = "{\"email\":\"USER%d@Example.com\"}".formatted(invitee);

        call(member, post(path), body).andExpect(status().isForbidden());
        call(owner, post(path), "{\"email\":\"메일 아님\"}").andExpect(status().isBadRequest());
        call(owner, post(path), body)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.email").value("user" + invitee + "@example.com"));
        String oldToken = invitationToken("user" + invitee + "@example.com");
        // 같은 이메일을 다시 초대하면 이전 링크는 못 쓴다
        call(owner, post(path), body).andExpect(status().isCreated());
        String token = invitationToken("user" + invitee + "@example.com");
        call(invitee, getRequest("/api/workspaces/invitations/" + oldToken), null)
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));

        call(member, getRequest("/api/workspaces/invitations/" + token), null)
                .andExpect(jsonPath("$.data.emailMatches").value(false));
        call(member, post("/api/workspaces/invitations/" + token + "/accept"), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INVITATION_EMAIL_MISMATCH"));
        call(invitee, getRequest("/api/workspaces/invitations/" + token), null)
                .andExpect(jsonPath("$.data.workspaceName").value("팀 워크스페이스"))
                .andExpect(jsonPath("$.data.emailMatches").value(true))
                .andExpect(jsonPath("$.data.member").value(false));
        call(invitee, post("/api/workspaces/invitations/" + token + "/accept"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.myRole").value("MEMBER"));

        call(invitee, getRequest("/api/workspaces/" + workspaceId), null).andExpect(status().isOk());
        call(invitee, post("/api/workspaces/invitations/" + token + "/accept"), null)
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
    }

    @Test
    void 소유자는_초대_대기_목록을_보고_다시_보내거나_취소한다() throws Exception {
        Long owner = newUser();
        Long member = newUser();
        Long invitee = newUser();
        Long workspaceId = createWorkspace(owner);
        join(workspaceId, owner, member);
        String path = "/api/workspaces/" + workspaceId + "/invitations";
        String email = "user" + invitee + "@example.com";
        call(owner, post(path), "{\"email\":\"" + email + "\"}").andExpect(status().isCreated());
        String firstToken = invitationToken(email);

        call(member, getRequest(path), null).andExpect(status().isForbidden());
        Long invitationId = id(call(owner, getRequest(path), null)
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].email").value(email))
                .andExpect(jsonPath("$.data[0].expired").value(false)), "$.data[0].invitationId");
        // 초대 메일 속 화면에 초대한 사람 이름이 보인다 (MSG-059)
        call(invitee, getRequest("/api/workspaces/invitations/" + firstToken), null)
                .andExpect(jsonPath("$.data.inviterName").value("user" + owner));

        // 다시 보내면 이전 링크는 못 쓰고 새 초대 하나만 남는다
        call(owner, post(path + "/" + invitationId + "/resend"), null).andExpect(status().isOk());
        call(invitee, getRequest("/api/workspaces/invitations/" + firstToken), null)
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        Long resentId = id(call(owner, getRequest(path), null)
                .andExpect(jsonPath("$.data.length()").value(1)), "$.data[0].invitationId");
        String secondToken = invitationToken(email);

        call(member, deleteRequest(path + "/" + resentId), null).andExpect(status().isForbidden());
        call(owner, deleteRequest(path + "/" + resentId), null).andExpect(status().isOk());
        call(owner, getRequest(path), null).andExpect(jsonPath("$.data.length()").value(0));
        call(invitee, getRequest("/api/workspaces/invitations/" + secondToken), null)
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        call(owner, deleteRequest(path + "/" + resentId), null).andExpect(status().isNotFound());
    }

    @Test
    void 초대_링크_정보에_링크를_만든_사람_이름이_보인다() throws Exception {
        Long owner = newUser();
        Long visitor = newUser();
        Long workspaceId = createWorkspace(owner);
        String token = data(call(owner, post("/api/workspaces/" + workspaceId + "/invite-link"), null), "$.data.token");

        call(visitor, getRequest("/api/invites/" + token), null)
                .andExpect(jsonPath("$.data.inviterName").value("user" + owner));
    }

    /** SCRUM-480 참여 확인 창의 "멤버 N명 · 프로젝트 폴더 N개"와 멤버 사진 */
    @Test
    void 초대_정보에_멤버_수_폴더_수_먼저_들어온_멤버_4명이_보인다() throws Exception {
        Long owner = newUser();
        Long workspaceId = createWorkspace(owner);
        Long[] members = new Long[5];
        for (int i = 0; i < members.length; i++) {
            // 들어온 순서가 같은 시각으로 겹치지 않게 한다
            clock.advance(Duration.ofSeconds(1));
            members[i] = newUser();
            join(workspaceId, owner, members[i]);
        }
        // 기본 폴더 + 2개 만들고 1개 삭제 → 2개
        createFolder(workspaceId, owner, "기획", null);
        Long removed = createFolder(workspaceId, owner, "지울 폴더", null);
        call(owner, deleteRequest("/api/folders/" + removed), null).andExpect(status().isOk());

        Long visitor = newUser();
        String linkToken = data(call(owner, post("/api/workspaces/" + workspaceId + "/invite-link"), null), "$.data.token");
        call(visitor, getRequest("/api/invites/" + linkToken), null)
                .andExpect(jsonPath("$.data.memberCount").value(6))
                .andExpect(jsonPath("$.data.folderCount").value(2))
                .andExpect(jsonPath("$.data.memberPreviews.length()").value(4))
                .andExpect(jsonPath("$.data.memberPreviews[0].userId").value(owner))
                .andExpect(jsonPath("$.data.memberPreviews[0].name").value("user" + owner))
                .andExpect(jsonPath("$.data.memberPreviews[3].userId").value(members[2]));

        Long invitee = newUser();
        call(owner, post("/api/workspaces/" + workspaceId + "/invitations"), "{\"email\":\"user%d@example.com\"}".formatted(invitee))
                .andExpect(status().isCreated());
        String mailToken = invitationToken("user" + invitee + "@example.com");
        call(invitee, getRequest("/api/workspaces/invitations/" + mailToken), null)
                .andExpect(jsonPath("$.data.memberCount").value(6))
                .andExpect(jsonPath("$.data.folderCount").value(2))
                .andExpect(jsonPath("$.data.memberPreviews.length()").value(4));

        // 로그인 전 미리보기에는 넣지 않는다 (멤버 이름·사진)
        mockMvc.perform(getRequest("/api/invites/" + linkToken + "/preview"))
                .andExpect(jsonPath("$.data.memberPreviews").doesNotExist());
    }

    @Test
    void 로그인_전에도_초대_첫_화면에_워크스페이스_이름과_초대한_사람이_보인다() throws Exception {
        Long owner = newUser();
        Long invitee = newUser();
        Long workspaceId = createWorkspace(owner);
        String linkToken = data(call(owner, post("/api/workspaces/" + workspaceId + "/invite-link"), null), "$.data.token");
        call(owner, post("/api/workspaces/" + workspaceId + "/invitations"), "{\"email\":\"user%d@example.com\"}".formatted(invitee))
                .andExpect(status().isCreated());
        String mailToken = invitationToken("user" + invitee + "@example.com");

        // 토큰 없이(로그인 전) 부른다
        mockMvc.perform(getRequest("/api/invites/" + linkToken + "/preview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceName").value("팀 워크스페이스"))
                .andExpect(jsonPath("$.data.inviterName").value("user" + owner));
        mockMvc.perform(getRequest("/api/workspaces/invitations/" + mailToken + "/preview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inviterName").value("user" + owner));
        mockMvc.perform(getRequest("/api/invites/없는토큰/preview"))
                .andExpect(jsonPath("$.code").value("INVITE_LINK_INVALID"));
        mockMvc.perform(getRequest("/api/workspaces/invitations/없는토큰/preview"))
                .andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        // 미리보기 말고는 그대로 로그인이 필요하다
        mockMvc.perform(getRequest("/api/invites/" + linkToken)).andExpect(status().isUnauthorized());
    }

    /** 초대 메일 이벤트에 담긴 토큰 (메일로만 가므로 응답에는 없다). 같은 이메일이면 가장 최근 것 */
    private String invitationToken(String email) {
        return outboxEventRepository.findAll().stream()
                .filter(event -> event.getEventType().equals("MemberInvitedByEmail") && event.getPayload().contains(email))
                .reduce((first, second) -> second)
                .map(event -> com.jayway.jsonpath.JsonPath.<String>read(event.getPayload(), "$.payload.token"))
                .orElseThrow();
    }

    @Test
    void 소유자는_워크스페이스를_지우고_안의_폴더도_함께_지워진다() throws Exception {
        Long owner = newUser();
        Long member = newUser();
        Long workspaceId = createWorkspace(owner);
        join(workspaceId, owner, member);
        Long defaultFolder = defaultFolder(workspaceId, owner);
        Long project = createFolder(workspaceId, member, "기획", null);

        call(member, deleteRequest("/api/workspaces/" + workspaceId), null).andExpect(status().isForbidden());
        call(owner, deleteRequest("/api/workspaces/" + workspaceId), null).andExpect(status().isOk());

        call(member, getRequest("/api/workspaces"), null).andExpect(jsonPath("$.data.length()").value(0));
        call(owner, getRequest("/api/workspaces/" + workspaceId), null).andExpect(status().is4xxClientError());
        call(member, getRequest("/api/folders/" + project), null).andExpect(status().isNotFound());
        // 회의·회의록은 폴더 삭제와 같은 이벤트로 meeting·minutes가 지운다. 워크스페이스 삭제 표시로 STT 용어도 (REQ-225)
        assertThat(outboxContains("FolderDeleted", "\"workspaceId\":%d,\"folderIds\":[%d,%d],\"workspaceDeleted\":true"
                .formatted(workspaceId, defaultFolder, project))).isTrue();
    }

    @Test
    void 멤버가_아니면_워크스페이스에_들어갈_수_없다() throws Exception {
        Long workspaceId = createWorkspace(newUser());

        call(newUser(), getRequest("/api/workspaces/" + workspaceId), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("NOT_WORKSPACE_MEMBER"));
    }

    @Test
    void 초대_링크로_승인_없이_바로_참여한다() throws Exception {
        Long workspaceOwner = newUser();
        Long guest = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        String token = data(call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/invite-link"), null), "$.data.token");

        call(guest, post("/api/invites/" + token + "/join"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspaceId").value(workspaceId))
                .andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        call(guest, post("/api/invites/" + token + "/join"), null).andExpect(status().isOk());

        call(guest, getRequest("/api/workspaces/" + workspaceId), null).andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        call(guest, getRequest("/api/invites/" + token), null).andExpect(jsonPath("$.data.myStatus").value("MEMBER"));
        call(newUser(), post("/api/invites/wrong-token/join"), null)
                .andExpect(jsonPath("$.code").value("INVITE_LINK_INVALID"));
    }

    /** REQ-016~017·035 (레거시): 참여 요청 → 승인 */
    @Test
    void 초대_링크로_요청하고_소유자가_승인하면_멤버가_된다() throws Exception {
        Long workspaceOwner = newUser();
        Long guest = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        String token = data(call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/invite-link"), null)
                .andExpect(jsonPath("$.data.inviteUrl").value(startsWith("http://localhost:5173/invites/"))), "$.data.token");

        call(guest, getRequest("/api/invites/" + token), null).andExpect(jsonPath("$.data.myStatus").value("NONE"));
        Long requestId = id(call(guest, post("/api/invites/" + token + "/join-requests"), null)
                .andExpect(status().isCreated()), "$.data.joinRequestId");
        call(guest, getRequest("/api/invites/" + token), null).andExpect(jsonPath("$.data.myStatus").value("PENDING"));
        call(guest, post("/api/invites/" + token + "/join-requests"), null)
                .andExpect(jsonPath("$.code").value("JOIN_REQUEST_PENDING"));
        assertThat(outboxContains("MemberJoinRequested", "\"requesterUserId\":" + guest)).isTrue();

        call(workspaceOwner, getRequest("/api/workspaces/" + workspaceId + "/join-requests"), null)
                .andExpect(jsonPath("$.data[0].userId").value(guest))
                .andExpect(jsonPath("$.data[0].email").value("user" + guest + "@example.com"));
        call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/join-requests/" + requestId + "/approve"), null)
                .andExpect(status().isOk());

        call(guest, getRequest("/api/workspaces/" + workspaceId), null).andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        call(guest, getRequest("/api/invites/" + token), null).andExpect(jsonPath("$.data.myStatus").value("MEMBER"));
        assertThat(outboxContains("MemberJoinApproved", "\"userId\":" + guest)).isTrue();
        call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/join-requests/" + requestId + "/approve"), null)
                .andExpect(jsonPath("$.code").value("JOIN_REQUEST_ALREADY_DECIDED"));
    }

    @Test
    void 거절되면_다시_요청할_수_있다() throws Exception {
        Long workspaceOwner = newUser();
        Long guest = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        String token = data(call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/invite-link"), null), "$.data.token");
        Long requestId = id(call(guest, post("/api/invites/" + token + "/join-requests"), null), "$.data.joinRequestId");

        call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/join-requests/" + requestId + "/reject"), null)
                .andExpect(status().isOk());

        call(guest, getRequest("/api/invites/" + token), null).andExpect(jsonPath("$.data.myStatus").value("REJECTED"));
        call(guest, post("/api/invites/" + token + "/join-requests"), null).andExpect(status().isCreated());
    }

    @Test
    void 초대_링크는_1일_뒤_만료되고_새로_발급하면_이전_링크는_쓸_수_없다() throws Exception {
        Long workspaceOwner = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        String first = data(call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/invite-link"), null), "$.data.token");
        String second = data(call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/invite-link"), null), "$.data.token");

        call(newUser(), getRequest("/api/invites/" + first), null)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INVITE_LINK_INVALID"));
        call(newUser(), getRequest("/api/invites/" + second), null).andExpect(status().isOk());

        clock.advance(Duration.ofDays(1));
        call(newUser(), getRequest("/api/invites/" + second), null)
                .andExpect(jsonPath("$.code").value("INVITE_LINK_INVALID"));
    }

    @Test
    void 멤버_목록은_멤버_누구나_보고_초대_링크는_소유자만_다룬다() throws Exception {
        Long workspaceOwner = newUser();
        Long member = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        join(workspaceId, workspaceOwner, member);

        call(workspaceOwner, getRequest("/api/workspaces/" + workspaceId + "/members"), null)
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].role").value("OWNER"))
                .andExpect(jsonPath("$.data[1].email").value("user" + member + "@example.com"));
        call(member, getRequest("/api/workspaces/" + workspaceId + "/members"), null)
                .andExpect(jsonPath("$.data.length()").value(2));
        call(newUser(), getRequest("/api/workspaces/" + workspaceId + "/members"), null)
                .andExpect(jsonPath("$.code").value("NOT_WORKSPACE_MEMBER"));
        call(member, post("/api/workspaces/" + workspaceId + "/invite-link"), null).andExpect(status().isForbidden());
    }

    @Test
    void 소유자를_양도하면_넘긴_사람은_일반_멤버가_된다() throws Exception {
        Long workspaceOwner = newUser();
        Long member = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        join(workspaceId, workspaceOwner, member);

        call(workspaceOwner, putRequest("/api/workspaces/" + workspaceId + "/owner"), "{\"userId\":%d}".formatted(member))
                .andExpect(status().isOk());

        call(member, getRequest("/api/workspaces/" + workspaceId), null).andExpect(jsonPath("$.data.myRole").value("OWNER"));
        call(workspaceOwner, getRequest("/api/workspaces/" + workspaceId), null).andExpect(jsonPath("$.data.myRole").value("MEMBER"));
        call(workspaceOwner, post("/api/workspaces/" + workspaceId + "/invite-link"), null).andExpect(status().isForbidden());
    }

    @Test
    void 소유자와_폴더_소유자는_양도한_뒤에야_나갈_수_있다() throws Exception {
        Long workspaceOwner = newUser();
        Long owner = newUser();
        Long plain = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        join(workspaceId, workspaceOwner, owner);
        join(workspaceId, workspaceOwner, plain);
        createFolder(workspaceId, owner, "기획", null);

        call(workspaceOwner, deleteRequest("/api/workspaces/" + workspaceId + "/members/me"), null)
                .andExpect(jsonPath("$.code").value("OWNER_CANNOT_LEAVE"));
        call(owner, deleteRequest("/api/workspaces/" + workspaceId + "/members/me"), null)
                .andExpect(jsonPath("$.code").value("FOLDER_OWNERSHIP_REMAINING"));
        call(plain, deleteRequest("/api/workspaces/" + workspaceId + "/members/me"), null).andExpect(status().isOk());

        call(plain, getRequest("/api/workspaces/" + workspaceId), null).andExpect(status().isForbidden());
    }

    @Test
    void 탈퇴_전에_소유한_것을_알려_주고_소유한_것이_없을_때만_모든_워크스페이스에서_나간다() throws Exception {
        Long workspaceOwner = newUser();
        Long folderOwner = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        Long otherWorkspaceId = createWorkspace(workspaceOwner);
        join(workspaceId, workspaceOwner, folderOwner);
        join(otherWorkspaceId, workspaceOwner, folderOwner);
        Long folderId = createFolder(workspaceId, folderOwner, "기획", null);

        call(workspaceOwner, getRequest("/api/workspaces/ownership/me"), null)
                .andExpect(jsonPath("$.data.workspaces.length()").value(2));
        call(folderOwner, getRequest("/api/workspaces/ownership/me"), null)
                .andExpect(jsonPath("$.data.workspaces.length()").value(0))
                .andExpect(jsonPath("$.data.folders.length()").value(1));
        call(folderOwner, deleteRequest("/api/workspaces/memberships/me"), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WITHDRAW_OWNERSHIP_REMAINING"));
        call(folderOwner, getRequest("/api/workspaces/" + workspaceId), null).andExpect(status().isOk());

        inviteToFolder(folderId, folderOwner, workspaceOwner);
        call(folderOwner, putRequest("/api/folders/" + folderId + "/owner"), "{\"userId\":" + workspaceOwner + "}")
                .andExpect(status().isOk());
        call(folderOwner, deleteRequest("/api/workspaces/memberships/me"), null).andExpect(status().isOk());

        call(folderOwner, getRequest("/api/workspaces/" + workspaceId), null).andExpect(status().isForbidden());
        call(folderOwner, getRequest("/api/workspaces/" + otherWorkspaceId), null).andExpect(status().isForbidden());
        call(folderOwner, getRequest("/api/workspaces"), null).andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void 내보낸_멤버의_폴더는_가장_먼저_초대된_멤버에게_없으면_소유자에게_넘어간다() throws Exception {
        Long workspaceOwner = newUser();
        Long owner = newUser();
        Long first = newUser();
        Long second = newUser();
        Long workspaceId = createWorkspace(workspaceOwner);
        for (Long user : new Long[] {owner, first, second}) {
            join(workspaceId, workspaceOwner, user);
        }
        Long shared = createFolder(workspaceId, owner, "공유", null);
        Long alone = createFolder(workspaceId, owner, "혼자", null);
        inviteToFolder(shared, workspaceOwner, first);
        inviteToFolder(shared, workspaceOwner, second);

        call(workspaceOwner, deleteRequest("/api/workspaces/" + workspaceId + "/members/" + owner), null).andExpect(status().isOk());

        call(first, getRequest("/api/folders/" + shared), null).andExpect(jsonPath("$.data.isOwner").value(true));
        call(workspaceOwner, getRequest("/api/folders/" + alone), null).andExpect(jsonPath("$.data.isOwner").value(true));
        call(owner, getRequest("/api/folders/" + shared), null).andExpect(status().isForbidden());
    }
}
