# One-time data import

Every `*.sql` file placed here is run **once** by the API at startup, in name order, inside a
transaction. Successful files are recorded in the `app_data_import` table, so restarts and new image
versions never import them twice. A failing file is rolled back and retried on the next start (see
`docker compose logs api`).

Use it to load the content of an existing database, for example a dump made with
`backend/scripts/export_legacy_media.py` (data-only, `--on-conflict-do-nothing`). Copy the media files
that the script exports into `deploy/assets/`.

Dump files can contain personal data: they are git-ignored, delete them from the server after import.
