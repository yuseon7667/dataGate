package com.datagate.export.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;

/** 만료된 다운로드 파일을 주기적으로 지운다 (FR-11). 주기는 {@code datagate.export.cleanup-cron} (테스트는 "-"로 끔). */
@Component
public class ExportCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(ExportCleanupScheduler.class);

    private final ExportCleanupService cleanupService;

    public ExportCleanupScheduler(ExportCleanupService cleanupService) {
        this.cleanupService = cleanupService;
    }

    @Scheduled(cron = "${datagate.export.cleanup-cron}")
    public void run() throws IOException {
        int expired = cleanupService.deleteExpired();
        int orphans = cleanupService.deleteOrphans();
        if (expired + orphans > 0) {
            log.info("export 파일 정리: 만료 {}건, 주인 없는 파일 {}건", expired, orphans);
        }
    }
}
