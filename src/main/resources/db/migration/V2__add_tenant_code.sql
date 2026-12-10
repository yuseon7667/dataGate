-- V2: 테넌트 고유 code 추가
-- email이 테넌트 안에서만 유일하므로, 로그인할 때 tenant code로 테넌트를 먼저 특정한다 (FR-01).
-- 형식(영문 소문자·숫자·하이픈, 3~30자)은 애플리케이션(Tenant)에서 검증한다.

ALTER TABLE tenant
    ADD COLUMN code VARCHAR(30) NOT NULL AFTER name,
    ADD CONSTRAINT uk_tenant_code UNIQUE (code);
