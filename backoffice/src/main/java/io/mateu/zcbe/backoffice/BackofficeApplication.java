package io.mateu.zcbe.backoffice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/** Write side of the engine: contracts in Postgres, edited with Mateu. */
@SpringBootApplication
@EnableJpaRepositories(considerNestedRepositories = true)
public class BackofficeApplication {

    public static void main(String[] args) {
        SpringApplication.run(BackofficeApplication.class, args);
    }
}
