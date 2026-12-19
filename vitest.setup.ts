import 'fake-indexeddb/auto';

// Node 25+ exposes a disabled global `localStorage` (needs --localstorage-file)
// that shadows jsdom's Storage under Vitest; fall back to a plain in-memory one.
if (typeof globalThis.localStorage === 'undefined') {
  const store = new Map<string, string>();
  const storage: Storage = {
    get length() {
      return store.size;
    },
    clear: () => store.clear(),
    getItem: (key) => store.get(key) ?? null,
    key: (index) => Array.from(store.keys())[index] ?? null,
    removeItem: (key) => {
      store.delete(key);
    },
    setItem: (key, value) => {
      store.set(String(key), String(value));
    },
  };
  for (const target of [globalThis, window]) {
    Object.defineProperty(target, 'localStorage', { value: storage, configurable: true });
  }
}

// React Router's data router builds a Request with jsdom's AbortSignal, which
// Node's undici Request rejects as "not an instance of AbortSignal". Tests do
// not abort navigations, so drop the incompatible signal in the test shim.
const NativeRequest = globalThis.Request;
if (typeof NativeRequest === 'function') {
  const CompatRequest = function (input: RequestInfo | URL, init?: RequestInit) {
    if (init && 'signal' in init) {
      const { signal: _signal, ...rest } = init;
      return new NativeRequest(input, rest);
    }
    return new NativeRequest(input, init);
  } as unknown as typeof Request;
  CompatRequest.prototype = NativeRequest.prototype;
  Object.setPrototypeOf(CompatRequest, NativeRequest);
  globalThis.Request = CompatRequest;
}

// jsdom has no matchMedia; several UI helpers read it.
if (!window.matchMedia) {
  window.matchMedia = ((query: string) =>
    ({
      matches: false,
      media: query,
      onchange: null,
      addEventListener: () => {},
      removeEventListener: () => {},
      addListener: () => {},
      removeListener: () => {},
      dispatchEvent: () => false,
    }) as unknown as MediaQueryList) as typeof window.matchMedia;
}
