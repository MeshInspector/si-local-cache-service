# Local Cache Service API

Base URL: `http://localhost:33233`

This service exposes local system and file endpoints and proxies selected Meshlib Cases API endpoints. It manages OAuth tokens locally.

- Remote Meshlib Base URL (dev): `https://api.dev.example.com`

Notes
- Request and response format — JSON unless stated otherwise.
- This service does not enforce authentication on incoming requests. Instead, it uses an access token you provide via the `/auth/token` endpoint and automatically refreshes it when needed.
- Before calling any proxied endpoints, initialize tokens with `/auth/token`.
- Errors from the remote Meshlib API are proxied as-is (status codes and bodies). Local endpoints return standard HTTP statuses as described below.
- Timestamps — ISO‑8601 in responses where present.

---

## Static UI

- GET `/` → redirects to `/index.html`
- GET `/index.html`, `/case.html` — static pages bundled with the app

---

## System endpoints (local)

### Get current user
- Method: GET
- URL: `http://localhost:33233/system/current-user`
- Description: Returns info about the current Meshlib user inferred from the locally stored token. If there is no valid token, returns 401.

Response
- 200 OK

Example body
```
{
  "firstName": "Jane",
  "lastName": "Doe",
  "email": "jane.doe@example.com",
  "accountUid": "3b5a...",
  "accountName": "SmileInspector",
  "uid": "a4e1...",
  "tokenExpiration": "2025-11-06T08:12:34Z"
}
```

Possible errors
- 401 Unauthorized — no valid access token found
- 500 Internal Server Error — failure to fetch current user

### List local cases
- Method: GET
- URL: `http://localhost:33233/system/cases`
- Description: Returns the list of cases present in the local database (used by UI and diagnostics).

Response
- 200 OK — array of items

Item shape (UICaseItemDto)
```
{
  "caseId": "case-123",
  "name": "Case 123",
  "lastSyncTime": "2025-10-30T12:34:56Z",
  "status": "INSYNC|NOTSYNC|INPROGRESS|INIT|ERROR",
  "localModifiedAt": "2025-10-30T12:30:00Z",
  "filesCount": 42,
  "attempts": 0
}
```

### List local files of a case
- Method: GET
- URL: `http://localhost:33233/system/cases/{caseId}/files`
- Description: Returns the files of a case from the local database.

Path parameters
- `caseId` (string): Case identifier.

Response
- 200 OK — array of items

Item shape (UICaseFileItemDto)
```
{
  "uid": "7f8f6a52-1c2b-4e35-9b1b-5d0f7b0d8c11",
  "key": "uploads/cases/case-123/scan1.dcm",
  "caseId": "case-123",
  "checksum": "sha256:...",
  "fileSize": 1234567,
  "fileUpdatedAt": "2025-10-30T12:34:56Z"
}
```

Possible errors
- 400 Bad Request — missing or malformed `caseId`
- 500 Internal Server Error

---

## Authentication bootstrap (local)

- Method: POST
- URL: `http://localhost:33233/auth/token`
- Description: Stores the current access token, refresh token, and access token TTL (milliseconds) to be used for subsequent proxied requests. The service will refresh the access token automatically using the refresh token.

Request body (application/json)
```
{
  "accessToken": "eyJhbGciOi...",
  "refreshToken": "def50200...",
  "expiresInMs": 3600000
}
```

Response
- 200 OK — empty body

Possible errors
- 400 Bad Request — validation error
- 500 Internal Server Error

---

## Case uploads — create presigned upload URLs (proxied)

- Method: POST
- URL: `http://localhost:33233/v1/cases/{caseId}/uploads/presigned-urls`
- Proxies to: `https://api.dev.example.com/v1/cases/{caseId}/uploads/presigned-urls`
- Description: Initiates the upload of one or more files and returns presigned URLs for uploading. Each item corresponds to a file path from the request.

Path parameters
- `caseId` (string): Case identifier.

Request body (application/json)
```
{
  "filePaths": [
    "uploads/cases/case-123/scan1.dcm",
    "uploads/cases/case-123/scan2.dcm"
  ]
}
```

Response
- 200 OK — array of items

Item shape (PresignedUrlResponseItemDto)
```
{
  "uid": "7f8f6a52-1c2b-4e35-9b1b-5d0f7b0d8c11",
  "filePath": "uploads/cases/case-123/scan1.dcm",
  "url": "https://s3.amazonaws.com/bucket/..."
}
```

Possible errors (proxied)
- 400 Bad Request — invalid input (also returned locally if `caseId` is missing)
- 404 Not Found — case not found (from Meshlib)
- 423 Locked — case is locked by another user (from Meshlib)
- 401/403 — authentication/authorization errors (from Meshlib)

---

## Case uploads — complete

- Method: POST
- URL: `http://localhost:33233/v1/cases/{caseId}/uploads/complete`
- Proxies to: `https://api.dev.example.com/v1/cases/{caseId}/uploads/complete`
- Description: Confirms that the specified files (by their UIDs) have been uploaded and finalizes the upload process in Meshlib.

Path parameters
- `caseId` (string): Case identifier.

Request body (application/json)
```
{
  "uids": [
    "7f8f6a52-1c2b-4e35-9b1b-5d0f7b0d8c11",
    "8c2b9e77-54b2-4a6a-9f43-2f2ae7d6a2ce"
  ]
}
```

Response
- 204 No Content

Possible errors (proxied)
- 400 Bad Request — invalid input (also returned locally if `caseId` is missing)
- 404 Not Found — case or file not found
- 423 Locked — case is locked by another user
- 401/403 — authentication/authorization errors

---

## Case files — get download URLs by file paths (proxied)

- Method: POST
- URL: `http://localhost:33233/v1/cases/{caseId}/files/download-url`
- Proxies to: `https://api.dev.example.com/v1/cases/{caseId}/files/download-url`
- Description: Generates presigned URLs to download one or more case files by their file paths.

Path parameters
- `caseId` (string): Case identifier.

Request body (application/json)
```
{
  "filePaths": [
    "uploads/cases/case-123/scan1.dcm",
    "uploads/cases/case-123/scan2.dcm"
  ]
}
```

Response
- 200 OK — array of items (same shape as PresignedUrlResponseItemDto above)

Possible errors (proxied)
- 400 Bad Request — invalid input (also returned locally if `caseId` is missing)
- 404 Not Found — case or file not found
- 423 Locked — case is locked by another user
- 401/403 — authentication/authorization errors

---

## Local file content

### Download file by UID (local storage)
- Method: GET
- URL: `http://localhost:33233/v1/cases/{caseId}/files/{fileUid}`
- Description: Streams the file bytes from the local storage by its UID.

Path parameters
- `caseId` (string): Case identifier
- `fileUid` (UUID): File UID from the local DB

Response
- 200 OK — Content-Type: `application/octet-stream` — raw file bytes
- 400 Bad Request — invalid `caseId` or `fileUid`
- 404 Not Found — file not found
- 500 Internal Server Error

### Upload/replace file by UID (local storage)
- Method: PUT
- URL: `http://localhost:33233/v1/cases/{caseId}/files/{fileUid}`
- Description: Saves file bytes to local storage by mapping UID to the known `key` in DB. Body is binary stream.

Path parameters
- `caseId` (string): Case identifier
- `fileUid` (UUID): File UID from the local DB

Request
- Body: binary stream
- Content-Type: `application/octet-stream`

Response
- 201 Created — `File saved: <key>`
- 400 Bad Request — invalid `caseId` or `fileUid`
- 404 Not Found — no file record for the provided UID
- 500 Internal Server Error

### Delete files by paths (local + remote proxy orchestration)
- Method: DELETE
- URL: `http://localhost:33233/v1/cases/{caseId}/files`
- Description: Deletes given file paths from the case. Body is JSON with set of paths; service orchestrates the deletion and returns no content on success.

Path parameters
- `caseId` (string): Case identifier

Request body (application/json)
```
{
  "filePaths": [
    "uploads/cases/case-123/scan1.dcm"
  ]
}
```

Response
- 204 No Content
- 400 Bad Request — validation error
- 500 Internal Server Error

---

## Authorization model and headers

- Incoming requests to this local service do not require Authorization headers.
- The service forwards requests to Meshlib with a Bearer token obtained from `/auth/token` and auto-refreshed as needed.
- Content-Type: send `application/json` for JSON endpoints and `application/octet-stream` for binary uploads/downloads.

## Versioning

- Local paths mirror Meshlib v1 paths where applicable. Future versions may add `/v2` paths as Meshlib evolves.
