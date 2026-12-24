package team.upao.dev;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

import java.util.TimeZone;

@SpringBootApplication
@EnableJpaAuditing
@OpenAPIDefinition
public class PuntoDeSalApplication {

    public static void main(String[] args) {
        // Las columnas TIMESTAMP guardan UTC sin importar dónde corra el servidor
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(PuntoDeSalApplication.class, args);
    }

}
