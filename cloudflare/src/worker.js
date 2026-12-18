// Wrangler entry point. The implementation lives in worker-standalone.js, which is also the
// file you can paste into the dashboard editor, so `wrangler deploy` and a manual deploy can
// never drift apart again. DeviceRoom must be exported from this module for the binding.
export { default, DeviceRoom } from './worker-standalone.js';
