package io.mateu.zcbe.backoffice.booking;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Arrays;

/**
 * CORS of the booking API ({@code /v2/hotel/**}). A browser on the public demo calls it through the
 * site's proxy, which forwards the browser's {@code Origin} (the site's own), so that origin must be
 * allowed as well as local development. {@code zcbe.booking.allowed-origins}: comma-separated
 * Spring origin patterns; the default allows localhost / 127.0.0.1 on any port, the demo site and
 * its deploy previews ({@code https://<hash>--zcbe-demo.netlify.app}). Any other origin gets 403.
 */
@Configuration
public class BookingCors implements WebMvcConfigurer {

    public static final String DEFAULT_ORIGINS = "http://localhost:[*],http://127.0.0.1:[*],"
            + "https://zcbe-demo.netlify.app,https://*--zcbe-demo.netlify.app";

    private final String[] origins;

    public BookingCors(@Value("${zcbe.booking.allowed-origins:" + DEFAULT_ORIGINS + "}") String origins) {
        this.origins = Arrays.stream(origins.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/v2/hotel/**")
                .allowedOriginPatterns(origins)
                .allowedMethods("GET", "POST", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
    }
}
