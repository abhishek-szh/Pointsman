import { useMutation } from '@tanstack/react-query'
import { useState, type FormEvent } from 'react'
import { api, ApiError, type Session } from '../api'
import { Button, ErrorNote, Field } from '../components/ui'

export function SignIn({ enter }: { enter: (session: Session) => void }) {
  const [mode, setMode] = useState<'login' | 'register'>('login')
  const submit = useMutation({ mutationFn: (body: Record<string, FormDataEntryValue>) => api.authenticate(mode, body), onSuccess: enter })
  const fields = submit.error instanceof ApiError ? submit.error.fields : {}
  const register = mode === 'register'
  const onSubmit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    submit.mutate(Object.fromEntries(new FormData(e.currentTarget)))
  }
  return (
    <div className="grid min-h-screen lg:grid-cols-[3fr_2fr]">
      <div className="bg-ink flex flex-col justify-between gap-10 px-6 py-8 text-white sm:px-12 lg:py-12">
        <p className="text-xl font-semibold [font-stretch:80%]">Pointsman</p>
        <div>
          <p className="figure max-w-[16ch] text-4xl leading-[1.05] sm:text-6xl">Every job reaches the end of its line.</p>
          <svg aria-hidden viewBox="0 0 560 120" className="mt-10 w-full max-w-2xl" fill="none" strokeWidth="5" strokeLinejoin="round">
            <path d="M10 30H550" stroke="#8fa398" />
            <path d="M330 30L295 90H180L145 30" stroke="#fbb315" />
            {[[10, '#15231e'], [145, '#15231e'], [330, '#257de0'], [550, '#0aac23']].map(([x, fill]) => <circle key={x} cx={Math.min(Math.max(Number(x), 14), 546)} cy="30" r="11" fill={String(fill)} stroke="#e6ece6" />)}
            <circle cx="238" cy="90" r="11" fill="#fbb315" stroke="#e6ece6" />
          </svg>
        </div>
        <p className="max-w-[60ch] text-white/75">Workflows run on a fleet of workers. When one goes down, its jobs are picked up by the others.</p>
      </div>
      <main className="flex items-center px-6 py-10 sm:px-12">
        <form key={mode} onSubmit={onSubmit} className="mx-auto grid w-full max-w-sm gap-4">
          <h1>{register ? 'Create an account' : 'Sign in'}</h1>
          {submit.error && Object.keys(fields).length === 0 && <ErrorNote error={submit.error} />}
          {register && <>
            <Field label="Your name" error={fields.displayName}><input name="displayName" required maxLength={120} autoComplete="name" /></Field>
            <Field label="Organization" error={fields.organizationName} hint="You will be its administrator."><input name="organizationName" required maxLength={120} autoComplete="organization" /></Field>
          </>}
          <Field label="Email" error={fields.email}><input name="email" type="email" required autoComplete="email" /></Field>
          <Field label="Password" error={fields.password} hint={register ? 'At least 12 characters.' : undefined}>
            <input name="password" type="password" required minLength={register ? 12 : undefined} maxLength={register ? 72 : undefined} autoComplete={register ? 'new-password' : 'current-password'} />
          </Field>
          <Button type="submit" variant="primary" busy={submit.isPending}>{register ? 'Create account' : 'Sign in'}</Button>
          <p className="text-muted">
            {register ? 'Already registered?' : 'New here?'}{' '}
            <button type="button" className="link" onClick={() => { submit.reset(); setMode(register ? 'login' : 'register') }}>{register ? 'Sign in' : 'Create an account'}</button>
          </p>
        </form>
      </main>
    </div>
  )
}
