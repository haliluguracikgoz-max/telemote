// Repository paths used by the Android TV mock, the fixture generator and the self-test.
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));

/** tools/mock-tvs/androidtv */
export const MOCK_DIR = path.resolve(here, '..');
/** Repository root. */
export const REPO_ROOT = path.resolve(MOCK_DIR, '..', '..', '..');
/** shared/proto/androidtv */
export const PROTO_DIR = path.join(REPO_ROOT, 'shared', 'proto', 'androidtv');
/** shared/protocol-fixtures/androidtv */
export const FIXTURES_DIR = path.join(REPO_ROOT, 'shared', 'protocol-fixtures', 'androidtv');
/** TEST-ONLY keys and certificates of the mock (never used by the app). */
export const CERTS_DIR = path.join(MOCK_DIR, 'certs');
