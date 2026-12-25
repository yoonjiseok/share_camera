package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.sharecamera.common.ApiException;
import com.sharecamera.config.AppProperties;
import com.sharecamera.invite.AppLinkController;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The page behind the invite link for people without the app, and the files that let the
 * link open the app. Test configuration sets both store URLs, an Apple team id and two
 * Android certificate fingerprints.
 */
class InviteLandingTest extends IntegrationTest {

    @Test
    void theLandingPageShowsTheRoomAndTheWaysIntoTheApp() throws Exception {
        Session owner = newUser("방장");
        Session friend = newUser("친구");
        String roomId = createRoom(owner, "주말 <b>모임</b> & \"친구들\"");
        join(friend, roomId, owner);
        String code = createInvite(owner, roomId);

        // No login.
        MockHttpServletResponse response = getRaw("/i/" + code);

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("text/html;charset=UTF-8");
        String html = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("<html lang=\"ko\">");
        // The room name is escaped, never interpreted.
        assertThat(html).contains("주말 &lt;b&gt;모임&lt;/b&gt; &amp; &quot;친구들&quot;").doesNotContain("<b>모임</b>");
        assertThat(html).contains("친구 2명");
        assertThat(html).contains("href=\"sharecamera://i/" + code + "\"").contains("앱에서 열기");
        assertThat(html).contains("href=\"https://apps.example.test/app/id0000000000\"");
        // The Play Store link carries the invite code for after the installation.
        assertThat(html)
                .contains("href=\"https://play.example.test/store/apps/details?id=com.sharecamera.app&amp;referrer=invite_code%3D"
                        + code + "\"");
        // Not a web version of the app: no scripts, no images, nothing loaded from elsewhere.
        assertThat(html).doesNotContain("<script").doesNotContain("<img").doesNotContain("<link").doesNotContain("src=");
        assertThat(response.getHeader("Content-Security-Policy")).contains("default-src 'none'");
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
    }

    @Test
    void anExpiredOrRevokedInviteOffersNoWayIntoTheRoom() throws Exception {
        Session owner = newUser("방장");
        String roomId = createRoom(owner, "비밀 방");
        String revoked = createInvite(owner, roomId);
        createInvite(owner, roomId);

        MockHttpServletResponse response = getRaw("/i/" + revoked);

        assertThat(response.getStatus()).isEqualTo(200);
        String html = response.getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("초대 링크가 만료됐어요");
        // Neither the room's name nor an "open in app" link, and no code in the store link.
        assertThat(html).doesNotContain("비밀 방").doesNotContain("sharecamera://").doesNotContain("referrer=");
        assertThat(html).contains("https://apps.example.test/app/id0000000000");
    }

    @Test
    void anUnknownOrMalformedCodeIsAnsweredWithANotFoundPage() throws Exception {
        MockHttpServletResponse unknown = getRaw("/i/NoSuchCode123");
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat(unknown.getContentType()).isEqualTo("text/html;charset=UTF-8");
        assertThat(unknown.getContentAsString(StandardCharsets.UTF_8))
                .contains("초대 링크를 찾을 수 없어요")
                .doesNotContain("sharecamera://");

        // Whatever is in the path never reaches the page.
        MockHttpServletResponse malformed = getRaw("/i/%3Cscript%3Ealert(1)%3C%2Fscript%3E");
        assertThat(malformed.getStatus()).isIn(400, 404);
        assertThat(malformed.getContentAsString(StandardCharsets.UTF_8)).doesNotContain("<script").doesNotContain("alert(1)");
    }

    @Test
    void theAppLinkFilesAreGeneratedFromConfiguration() throws Exception {
        MockHttpServletResponse apple = getRaw("/.well-known/apple-app-site-association");
        assertThat(apple.getStatus()).isEqualTo(200);
        assertThat(apple.getContentType()).startsWith("application/json");
        JsonNode details = objectMapper.readTree(apple.getContentAsString()).get("applinks").get("details").get(0);
        assertThat(details.get("appIDs").get(0).asText()).isEqualTo("TESTTEAM01.com.sharecamera.app");
        assertThat(details.get("components").get(0).get("/").asText()).isEqualTo("/i/*");

        MockHttpServletResponse android = getRaw("/.well-known/assetlinks.json");
        assertThat(android.getStatus()).isEqualTo(200);
        assertThat(android.getContentType()).startsWith("application/json");
        JsonNode statement = objectMapper.readTree(android.getContentAsString()).get(0);
        assertThat(statement.get("relation").get(0).asText()).isEqualTo("delegate_permission/common.handle_all_urls");
        assertThat(statement.get("target").get("namespace").asText()).isEqualTo("android_app");
        assertThat(statement.get("target").get("package_name").asText()).isEqualTo("com.sharecamera.app");
        assertThat(statement.get("target").get("sha256_cert_fingerprints"))
                .extracting(JsonNode::asText)
                .containsExactly("AA:BB:CC:DD", "11:22:33:44");
    }

    @Test
    void theAppLinkFilesAreNotFoundWhileNotConfigured() {
        AppLinkController unconfigured = new AppLinkController(withLinks(
                new AppProperties.Links("", "", "sharecamera", "", "com.sharecamera.app", "com.sharecamera.app", List.of())));

        assertThatThrownBy(unconfigured::appleAppSiteAssociation)
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code().status().value()).isEqualTo(404));
        assertThatThrownBy(unconfigured::assetLinks)
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code().status().value()).isEqualTo(404));
    }

    @Test
    void aStoreButtonIsHiddenWhileItsUrlIsUnset() throws Exception {
        Session owner = newUser("방장");
        String code = createInvite(owner, createRoom(owner, "우리 방"));
        com.sharecamera.invite.InviteLandingController controller = new com.sharecamera.invite.InviteLandingController(
                inviteService,
                withLinks(new AppProperties.Links(
                        "", "https://play.example.test/details", "sharecamera", "", "", "", List.of())));

        String html = controller.landing(code).getBody();

        assertThat(html).doesNotContain("App Store");
        assertThat(html).contains("href=\"https://play.example.test/details?referrer=invite_code%3D" + code + "\"");
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.sharecamera.invite.InviteService inviteService;

    private static AppProperties withLinks(AppProperties.Links links) {
        return new AppProperties(null, null, null, null, null, null, null, null, null, null, links, null);
    }
}
