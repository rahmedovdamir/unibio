import { Brand, Icon, Notice } from '../components/index.js';

export function Closed() {
  return <main className="login-screen"><div className="login-top"><Brand /><span className="environment"><span /> Доступ закрыт</span></div>
    <section className="closed"><span className="icon-tile"><Icon name="lock" /></span><h1>Требуется защищённое соединение</h1>
      <p className="lead">Откройте UniBio по HTTPS, чтобы войти в университетский аккаунт.</p>
      <Notice>Проверьте адрес страницы и сертификат подключения.</Notice>
    </section>
  </main>;
}
