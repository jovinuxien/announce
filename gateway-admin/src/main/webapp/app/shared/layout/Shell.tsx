import { useState } from 'react';
import { Outlet } from 'react-router-dom';
import { Container } from 'react-bootstrap';
import TopBar from './TopBar';
import Sidebar from './Sidebar';
import ToastContainer from 'app/shared/notifications/ToastContainer';
import { useStaffSocket } from 'app/shared/notifications/useStaffSocket';

/**
 * Fixed top bar, collapsible sidebar on small screens, routed content. The shell also holds the one staff socket
 * of the session (`/ws/staff`: bulletins, queue and activity frames) and shows the toasts.
 */
export default function Shell() {
  const [open, setOpen] = useState(false);
  useStaffSocket();
  return (
    <div className="admin-shell">
      <ToastContainer />
      <TopBar onToggleSidebar={() => setOpen((o) => !o)} />
      <Sidebar open={open} onNavigate={() => setOpen(false)} />
      {open && <div className="admin-backdrop d-lg-none" onClick={() => setOpen(false)} aria-hidden />}
      <main className="admin-main">
        <Container fluid className="py-3">
          <Outlet />
        </Container>
      </main>
    </div>
  );
}
