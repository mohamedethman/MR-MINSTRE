-- DEVELOPMENT ONLY: known test accounts (admin / 123 ...).
-- Loaded only when APP_SEED_SQL_PATH includes this file (local docker-compose). NEVER in production.

INSERT INTO public.users (id, password, username) VALUES
(7, '$2a$10$rtQFR5j06dEp9nvbh6nrrOOOTnCz5gU0kIORB4JDrEpOc8tjF7C6K', 'admin'),
(8, '$2a$10$WNH.PGZXXiV4NROyfLxt5Od0dfnQEaiuE2LSopkGQ5S8uOK6EGVve', 'user'),
(9, '$2a$10$HRtFI3hpdkvDuU4RHba1te9RBf5hnXioXI0sarOiV6GCwSbMgcAJm', 'poster'),
(10, '$2a$10$fbWPj81LY7n2Xnjd6r9Be.B0ykhjr8T9wnqTWDPTp.3lrbUYnr88O', 'author')
ON CONFLICT DO NOTHING;

INSERT INTO public.users_roles (user_id, role_id) VALUES
(7, 1),
(8, 3),
(9, 1),
(10, 1)
ON CONFLICT DO NOTHING;

SELECT setval('public.users_id_seq', COALESCE((SELECT MAX(id) FROM public.users), 1), true);
