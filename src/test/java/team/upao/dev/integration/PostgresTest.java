package team.upao.dev.integration;

import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.services.s3.S3Client;
import team.upao.dev.integrations.culqi.client.CulqiProvider;
import team.upao.dev.integrations.factiliza.client.FactilizaClient;

import java.util.TimeZone;

/**
 * Levanta la aplicación completa contra un PostgreSQL desechable:
 * TEST_DB_URL=jdbc:postgresql://localhost:5432/pds_test (más TEST_DB_USER y TEST_DB_PASSWORD).
 * Las pruebas borran pedidos y pagos: el nombre de la base debe terminar en "_test".
 */
@EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = "jdbc:postgresql://.+_test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        // Las entidades deben coincidir con lo que crean las migraciones
        "spring.jpa.hibernate.ddl-auto=validate",
        "jwt.secret.key=dGVzdC10ZXN0LXRlc3QtdGVzdC10ZXN0LXRlc3QtdGVzdC10ZXN0LXRlc3QtdGVzdA==",
        "nubefact.api.token=test", "app.billing.enabled=true", "app.billing.igv=RESTAURANTE_MYPE",
        "app.billing.receipt-series=BBB1", "app.billing.invoice-series=FFF1",
        "factiliza.api.url=http://localhost", "factiliza.api.token=test",
        "app.culqi.enabled=true", "app.culqi.public-key=test", "app.culqi.secret-key=test",
        "app.culqi.rsa-public-key=test", "app.culqi.rsa-id=test",
        "cloud.aws.credentials.s3.access-key=test", "cloud.aws.credentials.s3.secret-key=test",
        "cloud.aws.region.static=us-east-1", "cloud.aws.s3.bucket-name=test"
})
abstract class PostgresTest {
    @MockitoBean
    protected CulqiProvider culqiProvider;
    @MockitoBean
    protected FactilizaClient factilizaClient;
    @MockitoBean
    protected S3Client s3Client;
    /** Nubefact simulado por HTTP: así se comprueba también el JSON que se le envía. */
    protected static final MockWebServer NUBEFACT = new MockWebServer();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        // Igual que main(): las columnas TIMESTAMP guardan UTC
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        registry.add("nubefact.api.url", () -> NUBEFACT.url("/cuenta").toString());
        registry.add("spring.datasource.url", () -> System.getenv("TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv().getOrDefault("TEST_DB_USER", "postgres"));
        registry.add("spring.datasource.password", () -> System.getenv().getOrDefault("TEST_DB_PASSWORD", ""));
    }
}
