import { Link, NavLink, Outlet, useNavigate } from 'react-router-dom';
import {
  Activity,
  Bot,
  Code2,
  FolderGit2,
  History,
  LayoutDashboard,
  LogOut,
  ShieldCheck,
} from 'lucide-react';
import { useAuth } from '../context/AuthContext';

const navItems = [
  { to: '/dashboard', label: 'Dashboard', icon: LayoutDashboard },
  { to: '/repos', label: 'Repositories', icon: FolderGit2 },
  { to: '/chat', label: 'AI Workspace', icon: Bot },
  { to: '/conversations', label: 'History', icon: History },
];

export default function AppLayout() {
  const { user, logout } = useAuth();
  const navigate = useNavigate();

  const handleLogout = () => {
    logout();
    navigate('/login');
  };

  return (
    <div className="min-h-screen bg-slate-950 text-slate-100 flex flex-col lg:flex-row">
      <aside className="w-full lg:w-64 border-b lg:border-b-0 lg:border-r border-slate-800/80 bg-slate-900/60 backdrop-blur flex flex-col justify-between">
        <div>
          <Link to="/dashboard" className="flex items-center gap-3 px-5 py-5 border-b border-slate-800/80">
            <div className="h-10 w-10 rounded-xl bg-gradient-to-br from-cyan-500 to-emerald-500 flex items-center justify-center shadow-lg shadow-cyan-500/20">
              <Code2 className="h-5 w-5 text-slate-950 stroke-[2.4]" />
            </div>
            <div>
              <div className="font-bold tracking-tight text-lg text-white leading-tight">Coderithm</div>
              <div className="text-[11px] text-cyan-400/90 font-medium">
                Understand Your Code. Engineer Smarter.
              </div>
            </div>
          </Link>

          <nav className="p-3 space-y-1 flex lg:flex-col overflow-x-auto">
            {navItems.map(({ to, label, icon: Icon }) => (
              <NavLink
                key={to}
                to={to}
                className={({ isActive }) =>
                  `flex items-center gap-3 px-3.5 py-2.5 rounded-lg text-sm font-medium transition-colors whitespace-nowrap ${
                    isActive
                      ? 'bg-cyan-500/15 text-cyan-300 border border-cyan-500/30'
                      : 'text-slate-400 hover:text-slate-100 hover:bg-slate-800/60 border border-transparent'
                  }`
                }
              >
                <Icon className="h-4 w-4 shrink-0" />
                <span>{label}</span>
              </NavLink>
            ))}
          </nav>
        </div>

        <div className="p-4 border-t border-slate-800/80 space-y-3">
          <div className="flex items-center gap-2 text-xs text-emerald-400/90 bg-emerald-500/10 border border-emerald-500/20 rounded-lg px-3 py-2">
            <ShieldCheck className="h-4 w-4 shrink-0" />
            <span>HITL Guard + Hybrid RAG</span>
          </div>

          <div className="flex items-center justify-between gap-2 px-1">
            <div className="min-w-0">
              <p className="text-xs font-semibold text-slate-200 truncate">{user?.fullName || 'Engineer'}</p>
              <p className="text-[11px] text-slate-400 truncate">{user?.email}</p>
            </div>
            <button
              type="button"
              onClick={handleLogout}
              title="Sign out"
              className="p-2 rounded-lg text-slate-400 hover:text-rose-300 hover:bg-slate-800 transition-colors"
            >
              <LogOut className="h-4 w-4" />
            </button>
          </div>
        </div>
      </aside>

      <main className="flex-1 min-w-0 flex flex-col">
        <header className="h-14 border-b border-slate-800/80 bg-slate-950/80 backdrop-blur px-6 flex items-center justify-between">
          <div className="text-xs text-slate-400 flex items-center gap-2">
            <Activity className="h-3.5 w-3.5 text-cyan-400" />
            <span>AI Engineering Assistant • pgvector + PostgreSQL FTS + MCP Agent</span>
          </div>
          <span className="hidden sm:inline-block text-xs font-medium text-slate-500">
            Coderithm — Understand Your Code. Engineer Smarter.
          </span>
        </header>

        <div className="flex-1 p-5 md:p-7 max-w-7xl w-full mx-auto">
          <Outlet />
        </div>
      </main>
    </div>
  );
}
