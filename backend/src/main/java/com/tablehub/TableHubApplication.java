package com.tablehub;

import com.tablehub.config.SingleInstanceGuard;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
@org.springframework.scheduling.annotation.EnableScheduling
public class TableHubApplication {

    public static void main(String[] args) {
        // 必须在 Spring 启动前抢单实例锁：否则第二个进程会先被 H2 的文件锁打一脸异常
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--app.single-instance-lock=")) {
                System.setProperty("app.single-instance-lock",
                        args[i].substring("--app.single-instance-lock=".length()));
            } else if (args[i].startsWith("--app.storage-root=")) {
                System.setProperty("app.storage-root", args[i].substring("--app.storage-root=".length()));
            }
        }
        SingleInstanceGuard.acquire();
        SpringApplication.run(TableHubApplication.class, args);
    }
}
