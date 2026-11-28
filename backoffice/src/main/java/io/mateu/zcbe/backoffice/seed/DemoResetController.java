package io.mateu.zcbe.backoffice.seed;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * {@code POST /api/admin/reset} with header {@code X-Reset-Token}: {@link DemoReset}. Exists only when
 * {@code zcbe.reset.token} is set (a public demo; never on a real write model). Not routed by the public
 * ingress: the nightly CronJob calls it inside the cluster.
 */
@RestController
@RequestMapping("/api/admin")
@ConditionalOnExpression("!'${zcbe.reset.token:}'.isBlank()")
public class DemoResetController {

    private final DemoReset reset;
    private final byte[] token;

    public DemoResetController(DemoReset reset, @Value("${zcbe.reset.token}") String token) {
        this.reset = reset;
        this.token = token.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> reset(@RequestHeader(value = "X-Reset-Token", required = false) String given) {
        if (given == null || !MessageDigest.isEqual(token, given.getBytes(StandardCharsets.UTF_8))) {
            return ResponseEntity.status(403).body(Map.of("error", "forbidden"));
        }
        return ResponseEntity.ok(reset.reset());
    }
}
