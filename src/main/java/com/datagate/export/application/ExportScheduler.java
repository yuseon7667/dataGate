package com.datagate.export.application;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 대기 중인 다운로드 작업을 주기적으로 처리한다 (FR-11). 주기는 {@code datagate.export.worker-cron} (테스트는 "-"로 끔).
 *
 * <p>같은 {@code @Scheduled} 작업은 앞 실행이 끝나야 다음 실행이 잡히므로, 서버 한 대에서는 파일을 한 번에 하나씩 만든다.
 */
@Component
public class ExportScheduler {

    private final ExportJobQueue queue;
    private final ExportWorker worker;

    public ExportScheduler(ExportJobQueue queue, ExportWorker worker) {
        this.queue = queue;
        this.worker = worker;
    }

    @Scheduled(cron = "${datagate.export.worker-cron}")
    public void run() {
        while (queue.recoverStale()) {
            // 멈춘 작업을 모두 되돌린다
        }
        while (worker.processNext()) {
            // 대기 작업이 없거나 시도가 실패할 때까지 이어서 처리한다
        }
    }
}
