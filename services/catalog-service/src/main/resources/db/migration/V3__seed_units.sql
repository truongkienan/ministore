-- The four unit codes named in docs/database-design.md:535. Reference data, so it is seeded by
-- migration rather than an API — nothing in the dashboard creates units. No ON CONFLICT guard
-- needed: Flyway runs each version exactly once.

INSERT INTO units (code, name) VALUES
                                   ('kg',    'Kilogram'),
                                   ('g',     'Gram'),
                                   ('bunch', 'Bunch'),
                                   ('piece', 'Piece');
