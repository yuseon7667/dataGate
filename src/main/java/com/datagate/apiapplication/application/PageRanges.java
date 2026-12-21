package com.datagate.apiapplication.application;

/** 목록 API의 page·size 범위 검사. 벗어나면 400(IllegalArgumentException). */
final class PageRanges {

    private PageRanges() {
    }

    static void check(int page, int size, int maxSize) {
        if (page < 0) {
            throw new IllegalArgumentException("page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > maxSize) {
            throw new IllegalArgumentException("size는 1 이상 " + maxSize + " 이하여야 합니다.");
        }
    }
}
