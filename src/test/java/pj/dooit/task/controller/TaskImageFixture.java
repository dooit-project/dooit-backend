package pj.dooit.task.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import pj.dooit.auth.service.JwtTokenService;
import pj.dooit.mail.MailService;
import pj.dooit.user.domain.User;
import pj.dooit.user.repository.UserRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = {
        "spring.batch.job.enabled=false", "spring.jpa.open-in-view=false",
        "spring.datasource.url=jdbc:h2:mem:${random.uuid};DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000",
        "spring.test.mockmvc.print-only-on-failure=false"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc(print = org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint.NONE)
abstract class TaskImageFixture {
    static final String TASKS = "/api/v1/tasks";
    static final String UPLOAD = TASKS + "/inbox-image";
    static final String AUTH = "/api/v1/auth";
    static final String DAY = "2026-12-30";
    static final String CACHE = "no-store, no-cache, max-age=0, must-revalidate";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired UserRepository users;
    @Autowired JwtTokenService tokens;
    @Autowired JdbcTemplate db;
    @MockitoBean MailService mailService;

    static String key() {
        return UUID.randomUUID().toString();
    }

    User user() {
        return users.save(new User(key() + "@example.com", "test", "fixture"));
    }

    String token(User user) {
        return tokens.createAccessToken(user).tokenValue();
    }

    static byte[] image(String format, int width, int height) throws Exception {
        BufferedImage pixels = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                pixels.setRGB(x, y, 0x2288cc);
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream out = new MemoryCacheImageOutputStream(bytes)) {
            ImageIO.write(pixels, format, out);
        }
        return bytes.toByteArray();
    }

    MockHttpServletRequestBuilder upload(String key, byte[] bytes, String note) {
        String encoded = Base64.getEncoder().encodeToString(bytes);
        if (note == null) {
            return json(post(UPLOAD), Map.of("imageBase64", encoded)).header("Idempotency-Key", key);
        }
        return json(post(UPLOAD), Map.of("imageBase64", encoded, "note", note)).header("Idempotency-Key", key);
    }

    MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, Object value) {
        return request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(value));
    }

    JsonNode call(String token, MockHttpServletRequestBuilder request, int status) throws Exception {
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        org.springframework.test.web.servlet.MvcResult result = mvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).as("HTTP %s (%s)", result.getRequest().getRequestURI(),
                result.getResolvedException()).isEqualTo(status);
        assertThat(result.getResponse().getHeader("Cache-Control")).isEqualTo(CACHE);
        JsonNode body = mapper.readTree(result.getResponse().getContentAsByteArray());
        if (status >= 400) {
            assertThat(body.path("status").asString()).isEqualTo("fail");
            assertThat(body.path("data").isNull()).isTrue();
            return body.path("error");
        }
        assertThat(body.path("status").asString()).isEqualTo("success");
        return body.path("data");
    }

    long id(JsonNode data) {
        return data.path("id").asLong();
    }

    int count(String sql, Object... params) {
        return db.queryForObject(sql, Integer.class, params);
    }

    void assertRows(long owner, int live, int deleted) {
        assertThat(count("select count(*) from task where owner_user_id=? and has_image", owner)).isEqualTo(live);
        assertThat(count("""
                select count(*) from task_image i join task t on t.id=i.task_id
                join task_image_receipt r on t.id=r.task_id
                where t.owner_user_id=? and r.owner_user_id=? and t.has_image and t.scope='PERSONAL'
                and t.workspace_id is null""", owner, owner)).isEqualTo(live);
        assertThat(count("select count(*) from task_image_receipt where owner_user_id=? and task_id is null", owner))
                .isEqualTo(deleted);
        assertThat(count("select count(*) from task_image i left join task t on t.id=i.task_id where t.id is null")).isZero();
    }
}
