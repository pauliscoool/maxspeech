# Account emails

**Not switched on yet (2026-12-27).** They go in the MaxSpeech Supabase project under Authentication, Emails. Paste a file again after changing it here.

| File | Supabase template | Subject |
|---|---|---|
| `confirm-signup.html` | Confirm sign up | Confirm your MaxSpeech email |
| `reset-password.html` | Reset password | Set a new MaxSpeech password |

- Supabase only allows its own templates to be changed with custom SMTP on. Plan: Resend (`smtp.resend.com`, port 465, user `resend`, password = a Resend API key with sending access). Our VPS can't send mail itself: its outgoing port 25 is blocked.
- The links go to `website/reset.html` with a `token_hash`, so nobody sees a supabase.co address.
