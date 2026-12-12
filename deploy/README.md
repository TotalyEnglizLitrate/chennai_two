# Self-hosting with nginx

The backend sends no CORS headers, so the site is served from the same origin as
a reverse proxy to it; `nginx.conf` does both.

1. `nix develop .#web --command bash -c 'cd web && npm run build'` (leave `VITE_*` unset)
2. Copy `web/dist/` to `/var/www/chennai-two`.
3. Install `nginx.conf` as a site, set `server_name`, add TLS (certbot, or
   Cloudflare's proxy in front, which must not cache `/api/*`).

Everyone's token and OTP pass through this server, so keep it to people you trust.
Use nginx rather than `vite preview` for anything public.
Prefer Cloudflare? See `../worker`.
