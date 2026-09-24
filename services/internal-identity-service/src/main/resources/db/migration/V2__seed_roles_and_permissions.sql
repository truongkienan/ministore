-- Base permission set and system roles.
-- These are public knowledge, not secrets, so seeding them in a migration is safe.
-- The bootstrap administrator is created at startup from environment variables.

INSERT INTO permissions (id, resource, action, description) VALUES
                                                                (gen_random_uuid(), 'product',   'read',   'View products'),
                                                                (gen_random_uuid(), 'product',   'create', 'Create products'),
                                                                (gen_random_uuid(), 'product',   'update', 'Modify products'),
                                                                (gen_random_uuid(), 'product',   'delete', 'Remove products'),
                                                                (gen_random_uuid(), 'category',  'read',   'View categories'),
                                                                (gen_random_uuid(), 'category',  'create', 'Create categories'),
                                                                (gen_random_uuid(), 'category',  'update', 'Modify categories'),
                                                                (gen_random_uuid(), 'category',  'delete', 'Remove categories'),
                                                                (gen_random_uuid(), 'inventory', 'read',   'View stock levels'),
                                                                (gen_random_uuid(), 'inventory', 'update', 'Adjust stock levels'),
                                                                (gen_random_uuid(), 'order',     'read',   'View orders'),
                                                                (gen_random_uuid(), 'order',     'update', 'Change order status'),
                                                                (gen_random_uuid(), 'customer',  'read',   'View customer profiles'),
                                                                (gen_random_uuid(), 'role',      'read',   'View roles'),
                                                                (gen_random_uuid(), 'role',      'create', 'Create roles'),
                                                                (gen_random_uuid(), 'role',      'update', 'Modify roles'),
                                                                (gen_random_uuid(), 'role',      'delete', 'Remove roles'),
                                                                (gen_random_uuid(), 'user',      'read',   'View internal users'),
                                                                (gen_random_uuid(), 'user',      'create', 'Create internal users'),
                                                                (gen_random_uuid(), 'user',      'update', 'Modify internal users'),
                                                                (gen_random_uuid(), 'audit',     'read',   'View audit logs');

INSERT INTO roles (id, name, description, is_system) VALUES
                                                         (gen_random_uuid(), 'ADMIN',           'Full access to every dashboard function', TRUE),
                                                         (gen_random_uuid(), 'CATALOG_MANAGER', 'Manages products, categories and stock',  TRUE),
                                                         (gen_random_uuid(), 'ORDER_MANAGER',   'Views and progresses orders',             TRUE);

-- ADMIN receives every permission that exists.
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r CROSS JOIN permissions p WHERE r.name = 'ADMIN';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.resource IN ('product', 'category', 'inventory')
WHERE r.name = 'CATALOG_MANAGER';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.resource IN ('order', 'customer') AND p.action = 'read'
WHERE r.name = 'ORDER_MANAGER';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.resource = 'order' AND p.action = 'update'
WHERE r.name = 'ORDER_MANAGER';
