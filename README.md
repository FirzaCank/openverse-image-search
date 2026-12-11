# Openverse image search

Type a few words and find matching photos. The search uses image pixels only.
The images come from the [Openverse](https://openverse.org) API. This project is made with Openverse. Openverse does not endorse it.

The system has three parts:

1. A Java Spring Boot **fetcher**. It downloads images from Openverse into a folder.
2. A Python **ingestion** step. It turns each image into a vector with CLIP and stores the vector in Milvus.
3. A Streamlit **search page**. It turns your text into a vector and shows the closest images.

## Quick start

You need Docker with Compose, about 5 GB of free disk and an internet connection.
The build downloads the CLIP model (about 600 MB) and the Python packages.
The first run downloads about 525 images at one request per second. Wait about 13 minutes.

```bash
# build all images, fetch images, ingest them, start the search page
docker compose up --build
```

Open <http://localhost:8501> when the `ingest` container has exited with code 0.
Before that, the page shows "The index is empty".

You can run the same command again. Your data stays:

- The fetcher skips the files it already has. Ingestion reports `unchanged`.
- Compose starts a new fetch job each time. If Openverse changes its result order, a rerun can add a few images. Ingestion reports them as `new`.
- Images and Milvus data live in Docker volumes. `docker compose down -v` deletes them.

Sometimes the fetch job ends with `FAILED` or `RATE_LIMITED` after it saved some images. The stack then continues with the images it has.
To fetch the rest later, run `curl -X POST http://localhost:8081/api/fetch-jobs`. Then run `docker compose run --rm --no-deps ingest`.

The fetch API is also on <http://localhost:8081>.

```bash
# start a job with the defaults (21 classes, 25 images per class)
curl -X POST http://localhost:8081/api/fetch-jobs
# start a small job
curl -X POST http://localhost:8081/api/fetch-jobs -H 'Content-Type: application/json' \
  -d '{"classes": ["dog", "cat"], "perClass": 5}'
# read the status of a job (use the jobId from the answer above)
curl http://localhost:8081/api/fetch-jobs/<jobId>
```

Tested on two machines:

- macOS arm64 with Docker Desktop 29.8 and 4 GB of memory for Docker.
- Ubuntu 26.04 x86_64 on an AWS EC2 `c7i-flex.large` with Docker 29.10.2, from a clean install on 2026-12-11. The first run took 21 minutes. Ingestion reported `new: 525`. A rerun reported `unchanged: 525`.

### Run without Docker

You need JDK 17, [uv](https://docs.astral.sh/uv/) and Python 3.12. Use three terminals.

```bash
# terminal 1: fetcher on port 8080, data goes to ./data
cd fetcher && ./mvnw spring-boot:run

# terminal 2: fetch images, then wait until the status is DONE
curl -X POST http://localhost:8080/api/fetch-jobs

# terminal 3: install, start Milvus Lite as a server, ingest, search page
cd search && uv sync
uv run milvus-lite server --data-dir ../data/milvus --host 127.0.0.1 --port 19530 &
uv run python -m imgsearch.ingest
uv run streamlit run src/imgsearch/app.py
```

Milvus Lite allows one process per data folder. The server mode lets ingestion and the search page share one index.
The first ingest run downloads the CLIP model (about 600 MB) into the Hugging Face cache.

### Tests

```bash
# Java: 67 tests
cd fetcher && ./mvnw test
# Python: 58 fast tests, plus 1 slow test that loads the real model
cd search && uv run pytest
cd search && uv run pytest -m slow
```

## Architecture

```mermaid
flowchart LR
  OV["Openverse API"] -->|"search + thumbnail"| F["Fetcher<br/>Spring Boot"]
  F -->|"images/{id}.jpg"| IMG[("data/images")]
  F -->|"manifest.jsonl"| MAN[("manifest<br/>evaluation only")]
  F -->|"attribution.jsonl"| ATT[("attribution<br/>credits only")]
  IMG --> ING["Ingest<br/>Python + CLIP"]
  ING -->|"id, file_name, sha256, vector"| MIL[("Milvus Lite<br/>server")]
  MIL --> APP["Streamlit app<br/>text to CLIP to search"]
  IMG --> APP
  ATT --> APP
  MAN -.-> EVAL["evaluate.py"]
  MIL -.-> EVAL
```

Solid arrows are the main flow. Dashed arrows are the evaluation path.

| Data | Written by | Read by | Never read by |
|---|---|---|---|
| `data/images/{openverse_id}.{ext}` | fetcher | ingest, app (display) | |
| `data/metadata/manifest.jsonl` (id, class, title, tags) | fetcher | `evaluate.py` | ingest, app |
| `data/metadata/attribution.jsonl` (creator, license, links) | fetcher | app (credits) | ingest |
| Milvus collection `images_clip_vit_b_32` | ingest | app, `evaluate.py` | |

The Milvus schema has four fields: `id` (the Openverse id, the primary key), `file_name`, `sha256` and `embedding`.
It has no field for a title, a tag or a class. A test checks this.

### Fetcher API

| Call | Result |
|---|---|
| `POST /api/fetch-jobs` with no body | `202` and `{"jobId": "..."}`. Defaults: 21 classes, 25 images per class |
| `POST` with `{"classes": [...], "perClass": n}` | `202`. `perClass` must be 1 to 100, otherwise `400` |
| `POST` while a job runs | `409` |
| `GET /api/fetch-jobs/{id}` | status (`RUNNING`, `DONE`, `RATE_LIMITED`, `FAILED`) and counts per class |
| `GET /actuator/health` | health check |

## Design decisions

Each row shows my choice, the main alternative, and what makes me change the choice.

| Decision | Alternative | Why this choice | Change it when |
|---|---|---|---|
| Image vector from CLIP ViT-B/32 (`clip-ViT-B-32`, 512 dimensions) | Captions with a captioning model | One model encodes images and text. Sentence queries work. CPU cost is low | Users need to see why an image matched. Add captions |
| COSINE metric, FLAT index, vectors normalized | HNSW | About 525 vectors. FLAT is exact and needs no tuning | Search latency passes the target. Measure recall against FLAT first |
| Primary key `id` (the Openverse id), field `sha256`, always `upsert` | `auto_id`, or `sha256` as key | A rerun cannot create duplicates. A changed file replaces its vector. A deleted file loses its row | The same image comes with two ids. Ingestion already counts this as `duplicate_content` |
| Milvus Lite as a server | Milvus standalone (Milvus, etcd, MinIO) | Runs in about 100 MB of memory. Ingestion and the page can share it | Several writers or real traffic. Move to standalone or a managed Milvus |
| Own `HttpRetry` helper | Spring `RetryTemplate`, Resilience4j | The helper reads `Retry-After` and tells "wait a bit" from "daily quota gone". It is one small class | Many more clients need the same rules. Use a library |
| Thumbnails from `/v1/images/{id}/thumb/` | Original image URLs | One host, its own quota (20000 per day), small files | Higher resolution is needed |
| Anonymous Openverse access | Registered client | No secret exists, so none can leak | The daily quota of 1000 search calls is too small |
| One Python image for Milvus, ingest and app | Three images | One build. Ingest and app use the same model files | Image size matters more than build time |

Ingestion is a folder-to-collection sync:

| Case | Action | Report field |
|---|---|---|
| id not in Milvus | encode and upsert | `new` |
| id in Milvus, same `sha256` | skip | `unchanged` |
| id in Milvus, different `sha256` | encode and upsert | `changed` |
| id in Milvus, file gone | delete the row | `deleted` |
| file cannot be opened | skip, and delete a stale row | `unreadable` |
| same `sha256` under two ids | keep both rows | `duplicate_content` |

### Retry rules

The fetcher makes at most 4 calls per request.
It retries `429`, `5xx` and timeouts. It does not retry `400`, `401`, `403`, `404` and `424`.
It waits for `Retry-After` when the header has seconds. Otherwise it waits 2, 4 and 8 seconds plus 0 to 500 ms of jitter.
A `Retry-After` above 30 seconds on a `429` or a `5xx`, or a `429` after the last call, stops the job with status `RATE_LIMITED`.
A rerun continues, because files that exist count toward the target.

## Classes and counts

21 classes, 25 images each, 525 images, 26 MB. The fetcher saves only JPEG, PNG, WebP and GIF files.

`airplane, bicycle, butterfly, car, cat, chair, dog, elephant, giraffe, guitar, horse, lighthouse, motorcycle, penguin, pizza, sailboat, strawberry, tractor, train, umbrella, zebra`

The first fetch had 22 classes. I looked at every class by eye after the fetch.
`banana` had 8 images out of 25 that were food or people, not bananas. That is 32 percent, so I removed the class.
Other classes have about 4 or 5 images that are off topic. Examples are a toy car on a dollar note and a book cover in `penguin`.
The labels come from the search words of Openverse. They are not checked by hand.

## Example queries

All queries run on the 525 images. Each screenshot shows 8 results with score, creator, licence and source link.

| Query | Screenshot |
|---|---|
| `dog` (one word, the app adds "a photo of a") | [docs/screenshots/01-word-dog.png](docs/screenshots/01-word-dog.png) |
| `a dog playing in the snow` (sentence) | [docs/screenshots/02-sentence-dog-snow.png](docs/screenshots/02-sentence-dog-snow.png) |
| `red sports car` | [docs/screenshots/03-red-sports-car.png](docs/screenshots/03-red-sports-car.png) |
| `sunset over the sea` | [docs/screenshots/04-sunset-sea.png](docs/screenshots/04-sunset-sea.png) |
| `anjing di salju` (Indonesian, see limitations) | [docs/screenshots/05-indonesian-limit.png](docs/screenshots/05-indonesian-limit.png) |

![A dog playing in the snow](docs/screenshots/02-sentence-dog-snow.png)

The sentence query finds a dog in snow first. The next results are other dogs. The `tractor` image at place 7 shows a weak match.
`red sports car` finds a real red car first. Then it finds toy cars and car parts, because the `car` class holds such images. Place 8 is a guitar with a red body.

## Evaluation

Date 2026-12-11, model `clip-ViT-B-32`, 525 images in the index.

Precision at k (P@k) is the share of the top k results that carry the query class in the manifest:
`P@k = |top-k ids labeled with the query class| / k`.
The query for each class is `a photo of a {class}`. The baseline is the share of images that have the class.
For random ranking, P@k equals this baseline. Here it is 25 / 525 = 0.048.

| Query form | Mean P@5 | Mean P@10 | Baseline |
|---|---|---|---|
| With template `a photo of a {class}` | 1.00 | 0.99 | 0.048 |
| Bare class name | 0.98 | 0.98 | 0.048 |

With the template, the P@10 is below 1.00 for `car`, `horse` and `motorcycle` (0.90 each).
Without the template, `car` and `horse` drop to 0.80 at P@5.

```bash
# print the full table per class (needs the Milvus server and the data folder)
cd search && uv run python -m imgsearch.evaluate
```

Do not read these numbers as a quality claim. The classes are easy and far apart. Each class has only 25 images. The labels contain some noise.
A score near 1.00 only shows that the pipeline works. It does not show how the system handles hard queries.

### Measured on a MacBook (Apple silicon, CPU only)

| Item | Value |
|---|---|
| Fetch of 21 classes, 525 images, one request per second (Compose, first run) | 13 minutes |
| Ingest of 525 images (includes model load) | 26 seconds |
| Ingest rerun, nothing changed | 10 seconds, `new 0`, `unchanged 525` |
| Docker image `imgsearch-search` | 3.6 GB |
| Memory in Compose, 525 images indexed, after one search | app 439 MB, fetcher 243 MB, Milvus 101 MB. The ingest container peaked near 450 MB in a smaller run |

## Assumptions

- "Pixels only" means the vector and every indexed field come from the image file. The file name is the Openverse id, which carries no meaning.
- The class name is used to fetch images. It is stored only in `manifest.jsonl`, which only `evaluate.py` reads.
- A few hundred images means about 500. The brief names no number.
- A thumbnail is enough, because CLIP resizes to 224 by 224 pixels. Most thumbnails have a long edge of 600 pixels.
- A query of one or two words gets the prefix "a photo of a". A longer query stays unchanged.
- The class label of an image is the search word that found it. An image found by two classes has two rows in the manifest and one file.

## Known limitations

- CLIP ViT-B/32 is the small CLIP model. Its zero-shot accuracy on ImageNet is lower than the larger models.
- The model is trained mostly on English text. The Indonesian query `anjing di salju` finds dogs but ignores the snow.
- The search has no score threshold. A query outside the 21 classes, such as `a human is playing games`, returns the nearest images anyway. The scores are flat, about 0.23 to 0.26.
- The labels are noisy and the evaluation set is small. See the evaluation section.
- Milvus Lite 3.2.2 is a Python engine on top of FAISS. It is not the Milvus server. The `pymilvus` calls are the same, but I did not test Milvus standalone.
- Job status lives in memory. A restart loses it. The files on disk remain, so a rerun continues.
- The search page has no login. Do not expose it on the internet without a proxy that adds authentication.
- A malformed `Content-Type` header on a search response ends the job with status `FAILED`.

## Production path

| Area | Next step |
|---|---|
| Vector store | Milvus standalone or a managed service. Compare recall of HNSW with FLAT |
| Model | Larger CLIP or a multilingual text encoder for Indonesian queries. Compare on a labelled set |
| Evaluation | Labels checked by hand, harder queries, mAP |
| Fetching | Register an Openverse application for higher quotas. Keep job state in a database |
| Images | Object storage instead of a Docker volume |
| Operations | Metrics and alerts on fetch failures and ingest reports. Authentication in front of the page |

## Image credits

Images come from the Openverse API, under the licences shown on each image. Openverse does not endorse this project.
The dataset images are not in this repository. The screenshots show the images below.

| Creator | License | Source |
|---|---|---|
| ccbarr | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/30458688@N00/142520422) |
| Chen Vision | [BY-NC](https://creativecommons.org/licenses/by-nc/2.0/) | [link](https://www.flickr.com/photos/48453366@N08/8728178651) |
| Jim's Photos1 | [BY-NC](https://creativecommons.org/licenses/by-nc/2.0/) | [link](https://www.flickr.com/photos/48025139@N08/5774362254) |
| DrPizza | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/10073349@N05/3582913928) |
| Adam Tollinger | [BY-NC-ND](https://creativecommons.org/licenses/by-nc-nd/2.0/) | [link](https://www.flickr.com/photos/52184765@N00/116694391) |
| Lichfield Live | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/29762021@N02/4802145656) |
| Human_Descent | [BY-NC-SA](https://creativecommons.org/licenses/by-nc-sa/2.0/) | [link](https://www.flickr.com/photos/95222988@N00/6802912502) |
| Alex Balan | [BY-NC-SA](https://creativecommons.org/licenses/by-nc-sa/2.0/) | [link](https://www.flickr.com/photos/93665474@N00/3717404335) |
| Andrea Pelizzaro - my amateur pics | [CC0](https://creativecommons.org/publicdomain/zero/1.0/) | [link](https://www.flickr.com/photos/160949630@N04/44980956602) |
| davidyuweb | [BY-NC](https://creativecommons.org/licenses/by-nc/2.0/) | [link](https://www.flickr.com/photos/55514420@N00/3927529272) |
| enric archivell | [BY-NC-SA](https://creativecommons.org/licenses/by-nc-sa/2.0/) | [link](https://www.flickr.com/photos/10652225@N00/5450114893) |
| roger4336 | [BY-SA](https://creativecommons.org/licenses/by-sa/2.0/) | [link](https://www.flickr.com/photos/24736216@N07/2356095773) |
| Cryostasis | [BY-SA](https://creativecommons.org/licenses/by-sa/2.0/) | [link](https://www.flickr.com/photos/7831073@N07/462459755) |
| free pictures of money | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/126278138@N03/16687001674) |
| Sean MacEntee | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/18090920@N07/5982607204) |
| free pictures of money | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/126278138@N03/17307631842) |
| free pictures of money | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/126278138@N03/17123244049) |
| Sean MacEntee | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/18090920@N07/5982605198) |
| Flottesen | [BY-SA](https://creativecommons.org/licenses/by-sa/2.0/) | [link](https://www.flickr.com/photos/24759202@N05/4398321372) |
| victor.lavrentev | [PDM](https://creativecommons.org/publicdomain/mark/1.0/) | [link](https://www.flickr.com/photos/23082297@N07/2413472242) |
| Linda, Fortuna future | [BY-NC](https://creativecommons.org/licenses/by-nc/2.0/) | [link](https://www.flickr.com/photos/53470892@N08/39851343352) |
| gabepopa | [BY](https://creativecommons.org/licenses/by/2.0/) | [link](https://www.flickr.com/photos/56534467@N04/14719177594) |
| Photomatt28 | [BY-NC-ND](https://creativecommons.org/licenses/by-nc-nd/2.0/) | [link](https://www.flickr.com/photos/46837385@N03/9688023953) |
| Edgar Barany | [BY-NC-SA](https://creativecommons.org/licenses/by-nc-sa/2.0/) | [link](https://www.flickr.com/photos/40579921@N00/3340979213) |
| Photomatt28 | [BY-NC-ND](https://creativecommons.org/licenses/by-nc-nd/2.0/) | [link](https://www.flickr.com/photos/46837385@N03/14534901488) |
| ronnie44052 | [BY-SA](https://creativecommons.org/licenses/by-sa/2.0/) | [link](https://www.flickr.com/photos/38729188@N00/152309719) |
| Edgar Barany | [BY-NC-SA](https://creativecommons.org/licenses/by-nc-sa/2.0/) | [link](https://www.flickr.com/photos/40579921@N00/5171064725) |
| fd | [BY-NC](https://creativecommons.org/licenses/by-nc/2.0/) | [link](https://www.flickr.com/photos/44124473190@N01/6617141097) |
| iquitos | [BY-ND](https://creativecommons.org/licenses/by-nd/2.0/) | [link](https://www.flickr.com/photos/35576247@N07/3293282517) |
| heidiortolan | [BY-NC-ND](https://creativecommons.org/licenses/by-nc-nd/2.0/) | [link](https://www.flickr.com/photos/97188541@N00/5913105356) |
| praline3001 | [BY-NC-ND](https://creativecommons.org/licenses/by-nc-nd/2.0/) | [link](https://www.flickr.com/photos/38413484@N06/5816778767) |
