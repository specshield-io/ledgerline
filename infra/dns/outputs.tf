output "records" {
  description = "Managed host names."
  value = concat(
    [cloudflare_dns_record.www.name],
    [for r in cloudflare_dns_record.status : r.name],
    [for r in cloudflare_dns_record.labs : r.name],
  )
}
