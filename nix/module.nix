# NixOS module: serves the site from the host's nginx, with a Cloudflare DNS-01 cert.
# The Cloudflare record is orange-cloud (proxied); set SSL/TLS mode to "Full (strict)".
#
# The backend sends no CORS headers, so the same host also proxies it:
#   /api/             -> api.moving.tech
#   /transit-assets/  -> ny.assets.juspay.in
# Everyone's phone number, OTP and token pass through this host, but nothing is logged
# by the proxy locations.
#
#   imports = ["${inputs.chennai-two}/nix/module.nix"];
#
#   custom.chennaiTwo = {
#     src = inputs.chennai-two;
#     host = "chennai2.example.org";
#     acme = {
#       email = "admin@example.org";
#       cloudflareTokenFile = "/run/secrets/cloudflare-dns-token";   # bare API token
#     };
#   };
#
# `src` is the tree to build; set it to what was imported, as above, so nix doesn't copy
# the tree into the store a second time.
#
# The host needs services.nginx enabled; the ACME terms are accepted here.
{
  config,
  lib,
  pkgs,
  ...
}: let
  cfg = config.custom.chennaiTwo;

  package = pkgs.callPackage "${cfg.src}/nix/package.nix" {};

  # https://www.cloudflare.com/ips/
  cloudflareRanges = [
    "173.245.48.0/20"
    "103.21.244.0/22"
    "103.22.200.0/22"
    "103.31.4.0/22"
    "141.101.64.0/18"
    "108.162.192.0/18"
    "190.93.240.0/20"
    "188.114.96.0/20"
    "197.234.240.0/22"
    "198.41.128.0/17"
    "162.158.0.0/15"
    "104.16.0.0/13"
    "104.24.0.0/14"
    "172.64.0.0/13"
    "131.0.72.0/22"
    "2400:cb00::/32"
    "2606:4700::/32"
    "2803:f800::/32"
    "2405:b500::/32"
    "2405:8100::/32"
    "2a06:98c0::/29"
    "2c0f:f248::/32"
  ];

  # The visitor's address is only needed to enforce cloudflareOnly; nothing leaves this host.
  realIp = ''
    ${lib.concatMapStrings (range: "set_real_ip_from ${range};\n") cloudflareRanges}
    real_ip_header CF-Connecting-IP;
  '';

  # Upstreams see none of the visitor's headers and no access is logged.
  proxy = upstream: extra: {
    proxyPass = "https://${upstream}/";
    recommendedProxySettings = false;
    extraConfig = ''
      proxy_ssl_server_name on;
      proxy_set_header Host ${upstream};
      proxy_set_header Origin "";
      proxy_set_header Referer "";
      proxy_set_header Cookie "";
      proxy_set_header X-Forwarded-For "";
      proxy_set_header X-Real-IP "";
      proxy_set_header CF-Connecting-IP "";
      proxy_read_timeout 30s;
      access_log off;
      ${extra}
    '';
  };
in {
  options.custom.chennaiTwo = {
    host = lib.mkOption {
      type = lib.types.str;
      example = "chennai2.example.org";
      description = "Public host name of the site";
    };
    src = lib.mkOption {
      type = lib.types.path;
      default = ../.;
      defaultText = lib.literalExpression "the tree this module is in";
      description = "Chennai Two source tree";
    };
    cloudflareOnly = lib.mkOption {
      type = lib.types.bool;
      default = true;
      description = "Answer only connections from Cloudflare. Turn off if the DNS record is not proxied.";
    };
    acme = {
      email = lib.mkOption {
        type = lib.types.str;
        description = "Contact address for the certificate";
      };
      cloudflareTokenFile = lib.mkOption {
        type = lib.types.str;
        description = "File with a bare Cloudflare API token (Zone:DNS:Edit) for the DNS-01 challenge";
      };
    };
  };

  config = {
    security.acme = {
      acceptTerms = true;
      defaults.email = cfg.acme.email;
      certs.${cfg.host} = {
        dnsResolver = "1.1.1.1:53";
        dnsProvider = "cloudflare";
        credentialFiles.CLOUDFLARE_DNS_API_TOKEN_FILE = cfg.acme.cloudflareTokenFile;
        group = config.services.nginx.group;
      };
    };

    # $realip_remote_addr is the real peer: $remote_addr is already the visitor's by the
    # time access is checked.
    services.nginx.appendHttpConfig = lib.mkIf cfg.cloudflareOnly ''
      geo $realip_remote_addr $chennai_two_from_cloudflare {
        default 0;
        127.0.0.0/8 1;
        ::1 1;
        ${lib.concatMapStrings (range: "${range} 1;\n") cloudflareRanges}
      }
    '';

    services.nginx.virtualHosts.${cfg.host} = {
      useACMEHost = cfg.host;
      forceSSL = true;
      root = "${package}";
      extraConfig = lib.optionalString cfg.cloudflareOnly ''
        ${realIp}
        if ($chennai_two_from_cloudflare = 0) { return 444; }
      '';
      locations = {
        "/api/" = proxy "api.moving.tech" ''add_header Cache-Control "no-store" always;'';
        "/transit-assets/" = proxy "ny.assets.juspay.in" "";
        "/assets/".extraConfig = ''
          add_header Cache-Control "public, max-age=31536000, immutable";
        '';
        "= /stops.json".extraConfig = ''
          add_header Cache-Control "public, max-age=86400";
        '';
        "/" = {
          tryFiles = "$uri /index.html";
          extraConfig = ''
            add_header Cache-Control "no-cache";
          '';
        };
      };
    };
  };
}
