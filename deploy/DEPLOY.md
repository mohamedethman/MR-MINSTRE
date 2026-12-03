# Deploying domaines.gov.mr with Docker images

Source: `git@192.168.1.148:ethman/domains.gov.mr.git` → target: https://domaines.gov.mr (82.151.65.85)

| Image | Built from | Content |
|---|---|---|
| `domaines-web` | `Dockerfile` (repo root) | React build served by nginx; proxies `/api` and `/assets` to the API |
| `domaines-api` | `backend/Dockerfile` | Spring Boot API **+ the site content** (`backend/initial-data`) |

## 1. Why prod was empty

Prod and the dev backend (93.115.16.90:8090) do **not** use the same database. On 25/11/2026 prod
had only the seed data (0 actualités, annonces, slides, lois…), while the dev database had the real
content, in the old format (images and PDFs stored as base64 inside the tables).

## 2. The data is now inside the API image

`backend/initial-data/` holds the dev content converted to the current format:

- `sql/initial-content-v1.sql`: 10 actualités, 3 annonces, 2 slides (+ buttons), 3 lois, 1 projet,
  2 bibliothèque entries, the minister page, mot du ministre, sous-établissement, cabinet,
  categories and site information (with logo);
- `assets/`: the 29 images and PDFs those rows point to.

Contact messages and user accounts are not included.

When the `api` container starts, it:

1. creates any missing tables and columns (Hibernate; existing data is kept);
2. copies `initial-data/assets` into the media volume (files that already exist are left alone);
3. imports `initial-content-v1.sql` **once**. The import is recorded in the `app_data_import` table, so
   restarts and new versions never import it again. If it fails, it is rolled back and retried on the
   next start;
4. replays `config/seed-data.sql` (permissions, roles…; it never overwrites content);
5. creates the `ADMIN_USERNAME` account from `.env` if it doesn't exist.

So **deploying the image is enough**: whether the database is new or the current prod database, the
content is there after the first start. This was tested against a copy of the prod state: all 13
sections match the dev source (88 fields compared, 0 differences), media is served, and the site
shows the content.

To refresh the bundled content from dev later (before the site goes live, while dev is the reference):

```sh
cd backend
node scripts/export_from_api.mjs http://93.115.16.90:8090/api initial-data
```

Then rename the SQL to `initial-content-v2.sql` so it runs as a new import. Once the site is live and
edited in its admin, stop doing this: prod becomes the reference.

## 3. Build and publish the images

From the repository root, on a machine with Docker:

```sh
export REGISTRY=192.168.1.148:5050/ethman/domains.gov.mr   # your GitLab container registry
export TAG=v1.2
docker build -t $REGISTRY/domaines-web:$TAG .
docker build -t $REGISTRY/domaines-api:$TAG backend
docker push $REGISTRY/domaines-web:$TAG
docker push $REGISTRY/domaines-api:$TAG
```

If the production server cannot reach `192.168.1.148` (private network), copy the images instead:

```sh
docker save $REGISTRY/domaines-web:$TAG $REGISTRY/domaines-api:$TAG | gzip > domaines-$TAG.tar.gz
scp domaines-$TAG.tar.gz user@82.151.65.85:/opt/domaines/
ssh user@82.151.65.85 "gunzip -c /opt/domaines/domaines-$TAG.tar.gz | docker load"
```

## 4. Start on the server

Copy the `deploy/` folder to the server (e.g. `/opt/domaines/deploy`), then:

```sh
cd /opt/domaines/deploy
cp .env.example .env     # fill in REGISTRY, TAG, DB_PASSWORD, JWT_SECRET, ADMIN_USERNAME, ADMIN_PASSWORD
chmod 600 .env
docker compose --env-file .env pull        # skip if you used docker load
docker compose --env-file .env up -d
docker compose logs -f api
```

In the logs you should see:

```
Initial media: 29 file(s) copied ...
Data import: 'initial-content-v1.sql' imported.
DB seed 'file:./config/seed-data.sql' completed.
Bootstrap admin '<ADMIN_USERNAME>' created.
```

**Database choice**

- *New database in Docker (default)*: the `db` container starts empty and is filled on first start.
- *Keep the current prod database* (keeps prod's contact messages): set
  `DB_URL=jdbc:postgresql://<host>:5432/<db>` and its user and password in `.env`, then run
  `docker compose --env-file .env up -d api web`. The content is added without creating duplicates.
  If PostgreSQL runs on the same host, use `host.docker.internal` and add
  `extra_hosts: ["host.docker.internal:host-gateway"]` to the `api` service.

**HTTPS**: the web container listens on `127.0.0.1:8080`. Point the HTTPS server that currently serves
domaines.gov.mr (it answers through Express today) at `http://127.0.0.1:8080` for the whole site, and
stop the old Express and Java services. To serve without another proxy, set `WEB_BIND=0.0.0.0:80`
and add TLS in front.

## 5. Check

```sh
curl -s https://domaines.gov.mr/api/actualites | head -c 300
```

Open https://domaines.gov.mr: news, slides, laws (PDF), library, minister page and logo must show.
Log into `/admin` with the bootstrap admin and change its password, then remove `ADMIN_PASSWORD`
from `.env`.

**Security**: the old seed created the test accounts `admin` / `123`, `user`, `poster` and `author`, and
they exist in the current prod database. If you keep that database, delete them or change their
passwords in the admin panel (Utilisateurs). New databases no longer get them; they are only loaded
by the local `backend/docker-compose.yml`, from `config/seed-dev-users.sql`.

## 6. Extra dumps, new versions, rollback, backups

- Any other `*.sql` file placed in `deploy/data-import/` is also imported once (see the README there).
- New version: build and push with a new `TAG`, change `TAG` in `.env`, run `docker compose up -d`.
- Rollback: set `TAG` back to the previous version and run `docker compose up -d`.
- Backups: `docker compose exec db pg_dump -U domaine domaine > backup.sql` and the `media-data`
  volume (`docker run --rm -v deploy_media-data:/m -v $PWD:/b alpine tar czf /b/media.tgz -C /m .`).

## 7. Troubleshooting: broken images, empty news list

Symptom: the logo or other images show as broken, the news list says there are no news, and the
browser console shows `ERR_CONTENT_LENGTH_MISMATCH` or `ERR_INCOMPLETE_CHUNKED_ENCODING`. Small
files load, large ones (over ~100 KB) are cut off at a different byte on every request.

Check: the received size must equal `Content-Length`, and curl must exit with 0 (18 = cut off):

```sh
curl -s -o /dev/null -w "cl=%header{content-length} got=%{size_download}\n" https://domaines.gov.mr/api/assets/<file>.png
curl -s -o /dev/null -w "cl=%header{content-length} got=%{size_download}\n" http://127.0.0.1:8080/api/assets/<file>.png
```

Cause: an nginx proxy that cannot write the temp files it uses for large responses (`proxy_temp`
directory not writable by its worker user, or a full disk). Its error log shows
`open() ".../proxy_temp/..." failed (13: Permission denied)` or `No space left on device`.

- If `127.0.0.1:8080` is complete but `https://domaines.gov.mr` is cut off, the host's HTTPS proxy is the
  culprit: run `df -h`, fix the owner of its temp directory (e.g.
  `chown -R www-data /var/lib/nginx` or `/var/cache/nginx`), or add `proxy_max_temp_file_size 0;` to its
  `server` block, then `nginx -t && systemctl reload nginx`.
- The `web` container's own nginx (`deploy/nginx.conf`) already sets `proxy_max_temp_file_size 0`, so it
  never writes those temp files.
