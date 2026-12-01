# Firebase rules tests

Validates membership-scoped RTDB rules from the repo root `firebase.rules`.

```bash
# Terminal 1
firebase emulators:start --only database --project heartbeatz-rules-test

# Terminal 2
cd tools/firebase-rules-tests
npm install
npm test
```

Point the emulator at the rules file (firebase.json database.rules).
