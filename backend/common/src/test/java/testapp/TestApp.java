package testapp;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Lives outside io.flowforge so that component scans of the real applications never see it. */
@SpringBootApplication(scanBasePackages = "io.flowforge.common")
public class TestApp {
}
