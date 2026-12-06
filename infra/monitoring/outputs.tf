output "status_page_url" {
  description = "Public status page (works before the status CNAME exists)."
  value       = "https://${var.status_page_subdomain}.betteruptime.com"
}

output "monitors" {
  description = "Monitored URLs and whether each is active."
  value       = { for key, m in betteruptime_monitor.this : key => { url = m.url, paused = m.paused } }
}
