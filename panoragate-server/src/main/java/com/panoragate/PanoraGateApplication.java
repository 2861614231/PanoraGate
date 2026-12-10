package com.panoragate;

import com.panoragate.bootstrap.keys.DeploymentKeyCommands;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = {"com.ruoyi", "com.panoragate"}, exclude = DataSourceAutoConfiguration.class)
@EnableScheduling
public class PanoraGateApplication {
    public static void main(String[] args) {
        if (DeploymentKeyCommands.isCommand(args)) {
            System.exit(DeploymentKeyCommands.execute(args));
            return;
        }
        SpringApplication.run(PanoraGateApplication.class, args);
    }
}
