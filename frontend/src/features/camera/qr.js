export function acceptQr(value) {
  return typeof value === 'string' && value.length <= 4096 && value.trim().length > 0;
}
