package com.datagate.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/**
 * JPA Auditing 활성화. {@link com.datagate.common.common.BaseTimeEntity}의 일시 컬럼을 자동으로 채운다.
 * 메인 클래스에 붙이지 않고 별도 설정으로 둔 이유: @WebMvcTest 같은 슬라이스 테스트에서 JPA 없이 뜰 때 충돌하지 않게 하려고.
 */
@Configuration(proxyBeanMethods = false)
@EnableJpaAuditing
public class JpaAuditingConfig {
}
