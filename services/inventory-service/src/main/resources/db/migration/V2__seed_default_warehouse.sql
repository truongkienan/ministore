-- The single location everything stocks against today. Identified by its code,
-- never by a hardcoded UUID: code is UNIQUE and is the natural key, so the
-- service looks it up rather than carrying a magic constant.

INSERT INTO warehouses (id, code, name)
VALUES (gen_random_uuid(), 'DEFAULT', 'Default Warehouse');
