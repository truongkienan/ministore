-- Vietnam's 2025 administrative reform moved local government to two tiers:
-- province -> ward/commune, with the district level abolished entirely.
--
-- V1 modelled four levels, which no longer matches the country. Both tables are
-- still empty — V1 shipped no data and TASK-053 has not run — so this reshapes
-- them before any rows exist rather than migrating anything.
--
-- wards is dropped first because it references districts.

DROP TABLE wards;
DROP TABLE districts;

CREATE TABLE wards (
                       code          INT          PRIMARY KEY,
                       province_code INT          NOT NULL REFERENCES provinces (code),
                       name          VARCHAR(100) NOT NULL,
                       type          VARCHAR(20),
                       created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                       updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
                       CONSTRAINT uq_wards_province_name UNIQUE (province_code, name)
);

CREATE INDEX idx_wards_province ON wards (province_code);
