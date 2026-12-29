import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { Bot, FolderGit2, GitBranch, Loader2, Plus, Trash2 } from 'lucide-react';
import { repoApi } from '../api/endpoints';
import { formatApiError } from '../api/client';

export default function RepositoriesPage() {
  const [repos, setRepos] = useState([]);
  const [loading, setLoading] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState('');

  const [githubUrl, setGithubUrl] = useState('');
  const [name, setName] = useState('');
  const [defaultBranch, setDefaultBranch] = useState('main');
  const [description, setDescription] = useState('');

  const loadRepos = async () => {
    setLoading(true);
    try {
      const list = await repoApi.list();
      setRepos(list);
    } catch (err) {
      setError(formatApiError(err, 'Failed to load repositories'));
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    loadRepos();
  }, []);

  const handleCreate = async (e) => {
    e.preventDefault();
    setError('');
    setSubmitting(true);
    try {
      const created = await repoApi.create({
        githubUrl: githubUrl.trim(),
        name: name.trim() || null,
        defaultBranch: defaultBranch.trim() || 'main',
        description: description.trim() || null,
      });
      setRepos((prev) => [created, ...prev]);
      setGithubUrl('');
      setName('');
      setDescription('');
    } catch (err) {
      setError(formatApiError(err, 'Failed to register repository'));
    } finally {
      setSubmitting(false);
    }
  };

  const handleDelete = async (repoId, repoName) => {
    if (!window.confirm(`Delete repository "${repoName}" and all indexed chunks, vectors, and conversations?`)) {
      return;
    }
    setError('');
    try {
      await repoApi.remove(repoId);
      setRepos((prev) => prev.filter((r) => r.id !== repoId));
    } catch (err) {
      setError(formatApiError(err, 'Failed to delete repository'));
    }
  };

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-white">Repository Management</h1>
        <p className="text-sm text-slate-400">
          Connect public GitHub repositories for AST-aware chunking, pgvector embedding, and AI assistance.
        </p>
      </div>

      {error && (
        <div className="rounded-xl border border-rose-500/40 bg-rose-500/10 px-4 py-3 text-xs text-rose-200">
          {error}
        </div>
      )}

      <form
        onSubmit={handleCreate}
        className="rounded-xl border border-slate-800 bg-slate-900/70 p-5 space-y-4"
      >
        <div className="flex items-center gap-2 text-sm font-semibold text-white">
          <Plus className="h-4 w-4 text-cyan-400" />
          Connect Public GitHub Repository
        </div>

        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-4 gap-3">
          <label className="md:col-span-2 space-y-1">
            <span className="text-xs text-slate-400">GitHub HTTPS URL *</span>
            <input
              type="url"
              required
              value={githubUrl}
              onChange={(e) => setGithubUrl(e.target.value)}
              placeholder="https://github.com/owner/repository"
              className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-cyan-500"
            />
          </label>

          <label className="space-y-1">
            <span className="text-xs text-slate-400">Display Name (optional)</span>
            <input
              type="text"
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="owner/repository"
              className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-cyan-500"
            />
          </label>

          <label className="space-y-1">
            <span className="text-xs text-slate-400">Default Branch</span>
            <input
              type="text"
              value={defaultBranch}
              onChange={(e) => setDefaultBranch(e.target.value)}
              placeholder="main"
              className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-cyan-500"
            />
          </label>
        </div>

        <div className="flex flex-col sm:flex-row gap-3 items-stretch sm:items-end">
          <label className="flex-1 space-y-1">
            <span className="text-xs text-slate-400">Description (optional)</span>
            <input
              type="text"
              value={description}
              onChange={(e) => setDescription(e.target.value)}
              placeholder="Core backend services and documentation"
              className="w-full rounded-lg bg-slate-950 border border-slate-800 px-3 py-2 text-sm text-white focus:outline-none focus:border-cyan-500"
            />
          </label>

          <button
            type="submit"
            disabled={submitting}
            className="inline-flex items-center justify-center gap-2 px-5 py-2.5 rounded-lg bg-cyan-500 hover:bg-cyan-400 disabled:opacity-50 text-slate-950 font-semibold text-sm transition-colors"
          >
            {submitting ? <Loader2 className="h-4 w-4 animate-spin" /> : <Plus className="h-4 w-4" />}
            Connect Repository
          </button>
        </div>
      </form>

      <div className="space-y-3">
        {loading ? (
          <div className="text-xs text-slate-400 flex items-center gap-2">
            <Loader2 className="h-4 w-4 animate-spin text-cyan-400" /> Loading repositories...
          </div>
        ) : repos.length === 0 ? (
          <div className="rounded-xl border border-dashed border-slate-800 p-8 text-center text-sm text-slate-500">
            No repositories registered yet.
          </div>
        ) : (
          repos.map((repo) => (
            <div
              key={repo.id}
              className="rounded-xl border border-slate-800 bg-slate-900/70 p-5 flex flex-col md:flex-row md:items-center justify-between gap-4"
            >
              <div className="space-y-1.5 min-w-0">
                <div className="flex items-center gap-2.5">
                  <FolderGit2 className="h-4 w-4 text-cyan-400 shrink-0" />
                  <h3 className="text-base font-semibold text-white truncate">{repo.name}</h3>
                  <span
                    className={`text-[11px] font-semibold px-2.5 py-0.5 rounded-full ${
                      repo.status === 'READY'
                        ? 'bg-emerald-500/15 text-emerald-300 border border-emerald-500/30'
                        : repo.status === 'FAILED'
                        ? 'bg-rose-500/15 text-rose-300 border border-rose-500/30'
                        : 'bg-cyan-500/15 text-cyan-300 border border-cyan-500/30'
                    }`}
                  >
                    {repo.status}
                  </span>
                </div>
                <div className="flex flex-wrap items-center gap-4 text-xs text-slate-400">
                  <span className="font-mono truncate">{repo.githubUrl}</span>
                  <span className="inline-flex items-center gap-1">
                    <GitBranch className="h-3.5 w-3.5" /> {repo.defaultBranch}
                  </span>
                </div>
                {repo.description && <p className="text-xs text-slate-400">{repo.description}</p>}
              </div>

              <div className="flex flex-wrap items-center gap-2 shrink-0">
                <Link
                  to={`/repos/${repo.id}/indexing`}
                  className="px-3.5 py-2 rounded-lg bg-slate-800 hover:bg-slate-700 text-xs font-semibold text-slate-100 transition-colors"
                >
                  Indexing Progress
                </Link>
                <Link
                  to={`/repos/${repo.id}/chat`}
                  className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-lg bg-emerald-500/15 hover:bg-emerald-500/25 border border-emerald-500/30 text-xs font-semibold text-emerald-300 transition-colors"
                >
                  <Bot className="h-3.5 w-3.5" />
                  Ask AI
                </Link>
                <button
                  type="button"
                  onClick={() => handleDelete(repo.id, repo.name)}
                  className="p-2 rounded-lg text-slate-400 hover:text-rose-300 hover:bg-rose-500/10 transition-colors"
                  title="Delete repository"
                >
                  <Trash2 className="h-4 w-4" />
                </button>
              </div>
            </div>
          ))
        )}
      </div>
    </div>
  );
}
