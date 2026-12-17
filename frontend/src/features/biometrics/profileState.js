const MOCK = 'MOCK';
export function profileState(profile) {
  if (!profile) return ['Подключение', 'neutral'];
  if (profile.consentState === 'OUTDATED') return ['Согласие нужно обновить', 'warning'];
  const labels = {
    NOT_REGISTERED: ['Не зарегистрирован', 'neutral'], PENDING_CONFIRMATION: ['Ожидает подтверждения', 'warning'],
    ACTIVE: ['Готов к проверке', 'positive'], REVOKED: ['Доступ отозван', 'warning'],
    NEEDS_REENROLLMENT: ['Нужна новая регистрация', 'warning'], EXPIRED: ['Срок истёк', 'warning'],
    DELETED: ['Удалён', 'neutral'],
  };
  return labels[profile.state] || ['Статус недоступен', 'warning'];
}
export function profileReady(profile) {
  return profile?.source === MOCK && profile.state === 'ACTIVE' && profile.consentState === 'VALID';
}
