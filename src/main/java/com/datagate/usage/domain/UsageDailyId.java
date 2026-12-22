package com.datagate.usage.domain;

import java.io.Serializable;
import java.time.LocalDate;
import java.util.Objects;

/** {@link UsageDaily}의 복합 키 (api_key_id, usage_date). JPA {@code @IdClass}는 필드 이름이 엔티티와 같아야 한다. */
public class UsageDailyId implements Serializable {

    private Long apiKeyId;
    private LocalDate usageDate;

    protected UsageDailyId() {
    }

    public UsageDailyId(Long apiKeyId, LocalDate usageDate) {
        this.apiKeyId = apiKeyId;
        this.usageDate = usageDate;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof UsageDailyId other
                && Objects.equals(apiKeyId, other.apiKeyId) && Objects.equals(usageDate, other.usageDate);
    }

    @Override
    public int hashCode() {
        return Objects.hash(apiKeyId, usageDate);
    }
}
