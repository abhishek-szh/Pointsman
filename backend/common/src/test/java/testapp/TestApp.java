package testapp;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Lives outside io.pointsman so that component scans of the real applications never see it. */
@SpringBootApplication(scanBasePackages = "io.pointsman.common")
public class TestApp {
}
