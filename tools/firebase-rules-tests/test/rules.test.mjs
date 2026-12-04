/**
 * Firebase RTDB security rules tests (Emulator).
 *
 * Prerequisites:
 *   firebase emulators:start --only database
 *   cd tools/firebase-rules-tests && npm install && npm test
 *
 * Skips cleanly if the emulator is not running.
 */
import { describe, it, before, after } from 'node:test';
import assert from 'node:assert/strict';
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from '@firebase/rules-unit-testing';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const rulesPath = join(__dirname, '../../../firebase.rules');

let testEnv = null;
let emulatorUp = false;

before(async () => {
  try {
    const rules = readFileSync(rulesPath, 'utf8');
    testEnv = await initializeTestEnvironment({
      projectId: 'heartbeatz-rules-test',
      database: { rules, host: '127.0.0.1', port: 9000 },
    });
    emulatorUp = true;
  } catch (e) {
    console.warn('Skipping rules tests — emulator not available:', e.message);
    emulatorUp = false;
  }
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

function skipIfNoEmulator() {
  return !emulatorUp;
}

describe('HeartBeatz RTDB rules', () => {
  it('unauthenticated cannot read parties', async () => {
    if (skipIfNoEmulator()) return;
    const unauth = testEnv.unauthenticatedContext();
    await assertFails(unauth.database().ref('parties/p1').get());
  });

  it('authenticated non-member cannot read private party node', async () => {
    if (skipIfNoEmulator()) return;
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.database().ref('parties/p1').set({
        partyId: 'p1',
        partyName: 'Test',
        ownerId: 'host-uid',
        timestamp: 1,
        passwordProtected: false,
      });
    });
    const outsider = testEnv.authenticatedContext('outsider');
    await assertFails(outsider.database().ref('parties/p1').get());
  });

  it('owner can create party with matching ownerId', async () => {
    if (skipIfNoEmulator()) return;
    const host = testEnv.authenticatedContext('host-uid');
    await assertSucceeds(
      host.database().ref('parties/p2').set({
        partyId: 'p2',
        partyName: 'Host Party',
        ownerId: 'host-uid',
        timestamp: Date.now(),
        passwordProtected: false,
      })
    );
  });

  it('cannot create party with forged ownerId', async () => {
    if (skipIfNoEmulator()) return;
    const attacker = testEnv.authenticatedContext('attacker');
    await assertFails(
      attacker.database().ref('parties/p3').set({
        partyId: 'p3',
        partyName: 'Forged',
        ownerId: 'victim',
        timestamp: Date.now(),
        passwordProtected: false,
      })
    );
  });

  it('authenticated users can read party_discovery', async () => {
    if (skipIfNoEmulator()) return;
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.database().ref('party_discovery/p1').set({
        partyId: 'p1',
        partyName: 'Public Card',
        ownerId: 'host-uid',
        timestamp: 1,
        passwordProtected: true,
      });
    });
    const user = testEnv.authenticatedContext('anyone');
    await assertSucceeds(user.database().ref('party_discovery/p1').get());
  });

  it('non-member cannot write webrtc_signaling', async () => {
    if (skipIfNoEmulator()) return;
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await ctx.database().ref('parties/p4').set({
        partyId: 'p4',
        partyName: 'Sig',
        ownerId: 'host-uid',
        timestamp: 1,
      });
    });
    const outsider = testEnv.authenticatedContext('outsider');
    await assertFails(
      outsider.database().ref('parties/p4/webrtc_signaling/m1').set({
        type: 'offer',
        payload: '{}',
        senderId: 'outsider',
      })
    );
  });
});
