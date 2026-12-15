/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_ACCOUNTS_URL?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
