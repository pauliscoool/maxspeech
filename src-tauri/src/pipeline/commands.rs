/// Fast regex-based voice command detection.
/// Returns None if the text is regular dictation, Some(CommandResult) if it's a command.

pub enum CommandResult {
    ScratchThat,
    Rewrite(String),
    InsertText(String),
}

struct CommandPattern {
    phrases: &'static [&'static str],
    handler: fn(&str) -> CommandResult,
}

const COMMANDS: &[CommandPattern] = &[
    CommandPattern {
        phrases: &["scratch that", "undo that", "delete that", "never mind"],
        handler: |_| CommandResult::ScratchThat,
    },
    CommandPattern {
        phrases: &["new line", "newline"],
        handler: |_| CommandResult::InsertText("\n".to_string()),
    },
    CommandPattern {
        phrases: &["new paragraph"],
        handler: |_| CommandResult::InsertText("\n\n".to_string()),
    },
    CommandPattern {
        phrases: &["period", "full stop"],
        handler: |_| CommandResult::InsertText(".".to_string()),
    },
    CommandPattern {
        phrases: &["comma"],
        handler: |_| CommandResult::InsertText(",".to_string()),
    },
    CommandPattern {
        phrases: &["question mark"],
        handler: |_| CommandResult::InsertText("?".to_string()),
    },
    CommandPattern {
        phrases: &["exclamation mark", "exclamation point"],
        handler: |_| CommandResult::InsertText("!".to_string()),
    },
];

// Ordinary imperatives such as "make it work" are dictated content, not rewrite consent.
const REWRITE_PREFIXES: &[&str] = &["rewrite as "];

/// Transforms listed on the Transforms page. Whole-utterance match only: a dictation that
/// merely starts this way ("make it shorter than the last one because...") stays dictation.
/// Keep identical to Android `VoiceCommands.TRANSFORMS`.
const TRANSFORMS: &[&str] = &[
    "make it formal", "make it shorter", "make it casual", "make it longer",
    "make it clearer", "make it more polite", "make it more direct", "make it more confident",
    "bullet that", "fix grammar", "summarize that", "make it an email",
    "all caps", "all lowercase",
];
const MAX_TRANSLATE_TARGET_WORDS: usize = 3;

pub fn check_command(text: &str) -> Option<CommandResult> {
    if let Some(command) = super::faithful::formatting_command(text) {
        return Some(CommandResult::InsertText(command.to_string()));
    }
    let lower = text.to_lowercase();
    let trimmed = lower.trim().trim_end_matches('.');

    // Check exact-match commands
    for cmd in COMMANDS {
        for phrase in cmd.phrases {
            if trimmed == *phrase {
                return Some((cmd.handler)(trimmed));
            }
        }
    }

    let phrase = trimmed.trim_end_matches(['.', '!', '?', ',']).trim();
    if TRANSFORMS.contains(&phrase) {
        return Some(CommandResult::Rewrite(phrase.to_string()));
    }
    if let Some(target) = phrase.strip_prefix("translate to ") {
        let n = target.split_whitespace().count();
        if (1..=MAX_TRANSLATE_TARGET_WORDS).contains(&n) {
            return Some(CommandResult::Rewrite(phrase.to_string()));
        }
    }

    // "rewrite as <short instruction>"
    for prefix in REWRITE_PREFIXES {
        if let Some(instruction) = trimmed.strip_prefix(prefix) {
            // A real instruction is short; a long dictation that happens to start this way is speech.
            if !instruction.is_empty() && instruction.split_whitespace().count() <= 12 {
                return Some(CommandResult::Rewrite(instruction.to_string()));
            }
        }
    }

    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ordinary_imperatives_stay_dictation() {
        for text in [
            "make it work for everyone",
            "make that happen tomorrow",
            "change to the next page",
            "make this a priority",
        ] {
            assert!(check_command(text).is_none());
        }
        assert!(matches!(
            check_command("rewrite as formal"),
            Some(CommandResult::Rewrite(_))
        ));
        let long = format!("rewrite as {}", ["word"; 30].join(" "));
        assert!(check_command(&long).is_none());
    }

    #[test]
    fn advertised_transforms_fire_only_as_whole_utterances() {
        for text in ["Make it formal.", "bullet that", "Translate to Spanish.", "all caps!"] {
            assert!(matches!(check_command(text), Some(CommandResult::Rewrite(_))), "{text}");
        }
        for text in [
            "make it shorter than the last one we sent",
            "translate to Spanish the whole thing for the client tomorrow",
            "fix grammar later",
        ] {
            assert!(check_command(text).is_none(), "{text}");
        }
    }
}
