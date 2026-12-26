package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** Member caps per plan: free 10, subscription 30, prepaid 50 / 150 / 300 by tier. */
class MemberCapTest extends IntegrationTest {

    @Test
    void aFreeRoomTakesTenByEveryWayIn() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        seedMembers(roomId, 8);

        takesExactlyOneMore(owner, roomId);
        Session late = newUser("늦은 사람");
        String code = createInvite(owner, roomId);
        assertError(post("/v1/invites/" + code + "/accept", late.accessToken(), null), 409, "ROOM_FULL");
    }

    @Test
    void aSubscribedRoomTakesThirtyAndKeepsItsMembersWhenItBecomesFree() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "동호회");
        subscribe(roomId);
        seedMembers(roomId, 28);
        takesExactlyOneMore(owner, roomId);

        expireSubscription(roomId);

        Response room = get("/v1/rooms/" + roomId, owner.accessToken());
        assertThat(room.body().get("memberCount").asInt()).isEqualTo(30);
        assertThat(room.body().get("maxMembers").asInt()).isEqualTo(10);
        assertThat(room.body().get("memberPreview").size()).isEqualTo(8);
        assertThat(get("/v1/rooms/" + roomId + "/members?limit=100", owner.accessToken()).body().get("members").size())
                .isEqualTo(30);
        assertError(asResponse(joinRequest(createInvite(owner, roomId), "새 사람")), 409, "ROOM_FULL");
    }

    @Test
    void aPrepaidRoomTakesWhatItsTierSays() throws Exception {
        for (String[] tier : new String[][] {{"small", "50"}, {"medium", "150"}, {"large", "300"}}) {
            Session owner = newUser("방장");
            String roomId = createRoom(owner, "행사 " + tier[0]);
            prepay(roomId, tier[0], seoulDay(1));
            seedMembers(roomId, Integer.parseInt(tier[1]) - 2);
            takesExactlyOneMore(owner, roomId);
        }
    }

    @Test
    void joiningTogetherAtTheCapLetsOnlyOneIn() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "우리 방");
        seedMembers(roomId, 8);
        String code = createInvite(owner, roomId);

        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String nickname = "하객" + i;
            Callable<Integer> join = () -> {
                go.await();
                return joinRequest(code, nickname).getStatus();
            };
            results.add(pool.submit(join));
        }
        go.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> result : results) {
            statuses.add(result.get());
        }
        pool.shutdown();

        assertThat(statuses).filteredOn(status -> status == 200).hasSize(1);
        assertThat(statuses).filteredOn(status -> status == 409).hasSize(5);
        assertThat(members(roomId)).isEqualTo(10);
    }

    /** With one seat left a guest gets in and the next one does not. */
    private void takesExactlyOneMore(Session owner, String roomId) throws Exception {
        String code = createInvite(owner, roomId);
        assertThat(joinRequest(code, "마지막 자리").getStatus()).isEqualTo(200);
        int full = members(roomId);
        assertThat(get("/v1/rooms/" + roomId, owner.accessToken()).body().get("maxMembers").asInt())
                .isEqualTo(full);
        assertError(asResponse(joinRequest(code, "한 명 더")), 409, "ROOM_FULL");
        assertThat(members(roomId)).isEqualTo(full);
    }

    private int members(String roomId) {
        return jdbc.sql("SELECT count(*) FROM room_members WHERE room_id = :id AND left_at IS NULL")
                .param("id", UUID.fromString(roomId))
                .query(Integer.class)
                .single();
    }
}
