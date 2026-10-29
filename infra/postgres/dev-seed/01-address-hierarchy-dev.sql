-- =============================================================================
--  DEVELOPMENT FIXTURE — NOT OFFICIAL DATA. DO NOT RUN OUTSIDE LOCAL DEV.
-- =============================================================================
--
-- TASK-053 REMAINS OPEN. This is not a partial implementation of it. That task
-- requires importing the real published dataset through a repeatable migration;
-- this file does the opposite — a handful of rows inserted by hand, with
-- invented ward codes.
--
-- Why it exists: TASK-091 must validate that a chosen address belongs to the
-- customer, which needs an address, which needs a ward. address-service has
-- countries=0 provinces=0 wards=0, so every address creation returns
-- 400 UNKNOWN_WARD and the happy path cannot be exercised at all.
--
-- Deliberately NOT a Flyway migration and NOT under infra/postgres/init:
--   * db/migration would apply this to every environment, permanently.
--   * infra/postgres/init is mounted at /docker-entrypoint-initdb.d, so it
--     would run automatically on any fresh volume.
-- This directory is mounted nowhere. It runs only when a human runs it.
--
-- WHAT IS REAL:
--   VN / Vietnam / +84   ISO 3166-1 alpha-2 and the E.164 calling code
--   province 1  Ha Noi   long-standing GSO codes; both municipalities
--   province 79 HCMC     survived the 2025 two-tier reform
--
-- WHAT IS INVENTED: every ward code and every ward name.
--
-- Real Vietnamese ward codes are five digits — Phuong Phuc Xa is 00001 — so the
-- 9xxxxx codes here cannot collide with a genuine one, and when the real dataset
-- lands, any 9xxxxx row is unmistakably this file's and safe to delete. The
-- names say DEV so that an order's address snapshot announces itself instead of
-- looking like a real Hanoi address three phases from now.
--
-- ASCII only, deliberately. The database is UTF8 and diacritics would store
-- fine, but a fixture should not also be a test of psql's encoding handling on
-- Windows. The real dataset will carry proper diacritics.
--
-- Idempotent: ON CONFLICT DO NOTHING throughout, so running it twice is a no-op.
-- =============================================================================

INSERT INTO countries (code, name, phone_code) VALUES
    ('VN', 'Vietnam', '+84')
    ON CONFLICT (code) DO NOTHING;

INSERT INTO provinces (code, country_code, name, type) VALUES
                                                           (1,  'VN', 'Ha Noi',           'Thanh pho'),
                                                           (79, 'VN', 'Ho Chi Minh City', 'Thanh pho')
    ON CONFLICT (code) DO NOTHING;

-- INVENTED CODES AND NAMES. See the header.
INSERT INTO wards (code, province_code, name, type) VALUES
                                                        (900101, 1,  'DEV Ward Alpha (Ha Noi)', 'DEV-FIXTURE'),
                                                        (900102, 1,  'DEV Ward Bravo (Ha Noi)', 'DEV-FIXTURE'),
                                                        (900201, 79, 'DEV Ward Alpha (HCMC)',   'DEV-FIXTURE'),
                                                        (900202, 79, 'DEV Ward Bravo (HCMC)',   'DEV-FIXTURE')
    ON CONFLICT (code) DO NOTHING;

SELECT 'countries' AS t, count(*) FROM countries
UNION ALL SELECT 'provinces', count(*) FROM provinces
UNION ALL SELECT 'wards',     count(*) FROM wards
ORDER BY t;
