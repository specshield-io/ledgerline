# Records that existed in the specshieldlab.com zone before this stack (created by hand during the first AWS deployment
# and the website setup), adopted on the first apply. IDs are <zone id>/<record id>; list them with the Cloudflare API
# (docs/dns-monitoring-alerts.md). For another zone, replace or delete these blocks.

import {
  to = cloudflare_dns_record.www
  id = "67a51740ddebdf347a97d3e394dd868c/d4d82b29762d1954248528be0c70b8ea"
}

import {
  to = cloudflare_dns_record.apex
  id = "67a51740ddebdf347a97d3e394dd868c/f1983e3e57be618a22daf1cf0d6c1272"
}

import {
  to = cloudflare_dns_record.labs["ledgerline"]
  id = "67a51740ddebdf347a97d3e394dd868c/ba596b25e9616660793a5e327ef3eabe"
}

import {
  to = cloudflare_dns_record.acm_validation["_63242d2c89846fe802399e5367b637c4.labs.specshieldlab.com"]
  id = "67a51740ddebdf347a97d3e394dd868c/edae25f5104166d72db92081423af136"
}

import {
  to = cloudflare_dns_record.spf
  id = "67a51740ddebdf347a97d3e394dd868c/e12925593b2b14b1edf183082d24893c"
}

import {
  to = cloudflare_dns_record.dmarc
  id = "67a51740ddebdf347a97d3e394dd868c/d5d5e7762f62232b7704e43cd7b56561"
}
