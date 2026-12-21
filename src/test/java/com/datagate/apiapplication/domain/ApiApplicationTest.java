package com.datagate.apiapplication.domain;

import com.datagate.common.error.InvalidStateException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiApplicationTest {

    private static final Long DATASET = 10L;
    private static final Long OWNER_TENANT = 1L;
    private static final Long APPLICANT = 100L;
    private static final Long APPLICANT_TENANT = 2L;
    private static final Long REVIEWER = 200L;
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 19, 10, 0);

    private ApiApplication newApplication() {
        return new ApiApplication(DATASET, OWNER_TENANT, APPLICANT, APPLICANT_TENANT, "분석용");
    }

    @Test
    @DisplayName("새 신청은 REQUESTED이고 검토 정보가 비어 있다")
    void createdAsRequested() {
        ApiApplication app = newApplication();

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REQUESTED);
        assertThat(app.getReason()).isEqualTo("분석용");
        assertThat(app.getReviewedBy()).isNull();
        assertThat(app.getReviewedAt()).isNull();
        assertThat(app.getRejectReason()).isNull();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("신청 사유는 선택이다. 비어 있으면 null로 저장한다")
    void blankReasonIsNull(String reason) {
        assertThat(new ApiApplication(DATASET, OWNER_TENANT, APPLICANT, APPLICANT_TENANT, reason).getReason()).isNull();
    }

    @Test
    @DisplayName("신청 사유의 앞뒤 공백을 없앤다")
    void reasonIsStripped() {
        assertThat(new ApiApplication(DATASET, OWNER_TENANT, APPLICANT, APPLICANT_TENANT, "  분석용 ").getReason())
                .isEqualTo("분석용");
    }

    @Test
    @DisplayName("신청 사유 길이 경계: 1000자는 허용, 1001자는 거부 (공백 제거 후 기준)")
    void reasonLengthBoundary() {
        String max = " " + "가".repeat(1000) + " ";
        assertThat(new ApiApplication(DATASET, OWNER_TENANT, APPLICANT, APPLICANT_TENANT, max).getReason()).hasSize(1000);

        assertThatThrownBy(() -> new ApiApplication(DATASET, OWNER_TENANT, APPLICANT, APPLICANT_TENANT, "가".repeat(1001)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("1000");
    }

    @Test
    @DisplayName("자기 테넌트 데이터셋에는 신청할 수 없다 (400)")
    void cannotApplyToOwnTenant() {
        assertThatThrownBy(() -> new ApiApplication(DATASET, OWNER_TENANT, APPLICANT, OWNER_TENANT, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("자기 테넌트");
    }

    @Test
    @DisplayName("필수 ID가 없으면 만들 수 없다")
    void requiresIds() {
        assertThatThrownBy(() -> new ApiApplication(null, OWNER_TENANT, APPLICANT, APPLICANT_TENANT, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ApiApplication(DATASET, OWNER_TENANT, null, APPLICANT_TENANT, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("승인: REQUESTED → APPROVED, 검토자와 시각을 남긴다")
    void approve() {
        ApiApplication app = newApplication();

        app.approve(REVIEWER, NOW);

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.APPROVED);
        assertThat(app.getReviewedBy()).isEqualTo(REVIEWER);
        assertThat(app.getReviewedAt()).isEqualTo(NOW);
        assertThat(app.getRejectReason()).isNull();
    }

    @Test
    @DisplayName("반려: REQUESTED → REJECTED, 사유(앞뒤 공백 제거)와 검토자·시각을 남긴다")
    void reject() {
        ApiApplication app = newApplication();

        app.reject(REVIEWER, "  용도 불명확 ", NOW);

        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        assertThat(app.getRejectReason()).isEqualTo("용도 불명확");
        assertThat(app.getReviewedBy()).isEqualTo(REVIEWER);
        assertThat(app.getReviewedAt()).isEqualTo(NOW);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("반려 사유가 없으면 400이고 상태는 그대로다")
    void rejectRequiresReason(String reason) {
        ApiApplication app = newApplication();

        assertThatThrownBy(() -> app.reject(REVIEWER, reason, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REQUESTED);
        assertThat(app.getReviewedBy()).isNull();
    }

    @Test
    @DisplayName("반려 사유 길이 경계: 1자·500자는 허용, 501자는 거부 (공백 제거 후 기준)")
    void rejectReasonLengthBoundary() {
        ApiApplication one = newApplication();
        one.reject(REVIEWER, "a", NOW);
        assertThat(one.getRejectReason()).hasSize(1);

        ApiApplication max = newApplication();
        max.reject(REVIEWER, " " + "가".repeat(500) + " ", NOW);
        assertThat(max.getRejectReason()).hasSize(500);

        ApiApplication over = newApplication();
        assertThatThrownBy(() -> over.reject(REVIEWER, "가".repeat(501), NOW))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("500");
        assertThat(over.getStatus()).isEqualTo(ApplicationStatus.REQUESTED);
    }

    @Test
    @DisplayName("이미 승인된 신청은 다시 승인·반려할 수 없다 (409)")
    void approvedIsFinal() {
        ApiApplication app = newApplication();
        app.approve(REVIEWER, NOW);

        assertThatThrownBy(() -> app.approve(REVIEWER, NOW)).isInstanceOf(InvalidStateException.class);
        assertThatThrownBy(() -> app.reject(REVIEWER, "사유", NOW)).isInstanceOf(InvalidStateException.class);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.APPROVED);
        assertThat(app.getRejectReason()).isNull();
    }

    @Test
    @DisplayName("이미 반려된 신청은 다시 승인·반려할 수 없다 (409). 재신청은 새 레코드로 한다")
    void rejectedIsFinal() {
        ApiApplication app = newApplication();
        app.reject(REVIEWER, "사유", NOW);

        assertThatThrownBy(() -> app.approve(REVIEWER, NOW)).isInstanceOf(InvalidStateException.class);
        assertThatThrownBy(() -> app.reject(REVIEWER, "다른 사유", NOW)).isInstanceOf(InvalidStateException.class);
        assertThat(app.getStatus()).isEqualTo(ApplicationStatus.REJECTED);
        assertThat(app.getRejectReason()).isEqualTo("사유");
    }

    @Test
    @DisplayName("소유 테넌트 여부")
    void isOwnedBy() {
        ApiApplication app = newApplication();

        assertThat(app.isOwnedBy(OWNER_TENANT)).isTrue();
        assertThat(app.isOwnedBy(APPLICANT_TENANT)).isFalse();
    }

    @ParameterizedTest
    @EnumSource(ApplicationStatus.class)
    @DisplayName("상태 전이 표: REQUESTED에서 APPROVED·REJECTED로만 갈 수 있다")
    void transitionTable(ApplicationStatus from) {
        for (ApplicationStatus to : ApplicationStatus.values()) {
            boolean expected = from == ApplicationStatus.REQUESTED
                    && (to == ApplicationStatus.APPROVED || to == ApplicationStatus.REJECTED);
            assertThat(from.canTransitionTo(to)).as(from + " → " + to).isEqualTo(expected);
        }
    }
}
