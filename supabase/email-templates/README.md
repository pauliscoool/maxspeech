# Account emails

**Live since 2026-12-28.** They are in the MaxSpeech Supabase project under Authentication, Emails. Paste a file again after changing it here.

| File | Supabase template | Subject |
|---|---|---|
| `confirm-signup.html` | Confirm sign up | Confirm your MaxSpeech email |
| `reset-password.html` | Reset password | Set a new MaxSpeech password |

- Sent through Resend as `MaxSpeech <noreply@mail.maximus-dev.com>` (custom SMTP; Resend login pauldimov5@gmail.com, key "Supabase Integration"). Deleting that key stops all account emails. Our VPS can't send mail itself: its outgoing port 25 is blocked.
- The links go to `website/reset.html` with a `token_hash`, so nobody sees a supabase.co address.
