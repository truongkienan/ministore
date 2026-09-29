-- Administrative reference hierarchy: country > province > district > ward.
-- Read-mostly. Loaded once from an official dataset, rarely changed.
--
-- Primary keys are the official codes, not generated UUIDs. The code IS the
-- identity: it is issued by the government, stable, present in the published
-- dataset, and it is what customer_addresses stores as its cross-service
-- reference. A surrogate key would mean carrying a second identity for nothing.

CREATE TABLE countries (
                           code       CHAR(2)      PRIMARY KEY,
                           name       VARCHAR(100) NOT NULL UNIQUE,
                           phone_code VARCHAR(8),
                           created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           updated_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE provinces (
                           code         INT          PRIMARY KEY,
                           country_code CHAR(2)      NOT NULL REFERENCES countries (code),
                           name         VARCHAR(100) NOT NULL,
                           type         VARCHAR(20),
                           created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           CONSTRAINT uq_provinces_country_name UNIQUE (country_code, name)
);

CREATE INDEX idx_provinces_country ON provinces (country_code);

CREATE TABLE districts (
                           code          INT          PRIMARY KEY,
                           province_code INT          NOT NULL REFERENCES provinces (code),
                           name          VARCHAR(100) NOT NULL,
                           type          VARCHAR(20),
                           created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                           CONSTRAINT uq_districts_province_name UNIQUE (province_code, name)
);

CREATE INDEX idx_districts_province ON districts (province_code);

CREATE TABLE wards (
                       code          INT          PRIMARY KEY,
                       district_code INT          NOT NULL REFERENCES districts (code),
                       name          VARCHAR(100) NOT NULL,
                       type          VARCHAR(20),
                       created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                       updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                       CONSTRAINT uq_wards_district_name UNIQUE (district_code, name)
);

CREATE INDEX idx_wards_district ON wards (district_code);
