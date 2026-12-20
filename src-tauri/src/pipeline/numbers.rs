//! Spoken numbers to digits: "in one hour" -> "in 1 hour", "thirty minutes" -> "30 minutes".
//! Mirrored in Android `SpokenNumbers.kt`; keep both and their tests identical.
//! A bare small number ("one of them") and anything before a magnitude word ("one billion")
//! stays as spoken words.

const ONES: [&str; 20] = [
    "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
    "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen",
    "nineteen",
];
const TENS: [&str; 8] = [
    "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety",
];
const MAGNITUDES: [&str; 6] = [
    "thousand", "million", "billion", "trillion", "thousands", "millions",
];
const UNITS: &[&str] = &[
    "hour", "hours", "hr", "hrs", "minute", "minutes", "min", "mins", "second", "seconds", "sec",
    "secs", "day", "days", "week", "weeks", "month", "months", "year", "years", "percent",
    "dollar", "dollars", "buck", "bucks", "cent", "cents", "euro", "euros", "mile", "miles",
    "km", "kilometer", "kilometers", "meter", "meters", "feet", "inches", "pounds", "kg", "am",
    "pm", "oclock", "degrees",
];
// "one day I'll ..." is a story opener, not a count: only a lead-in like "in" makes it a count.
const SOFT_UNITS: [&str; 8] = ["day", "week", "month", "year", "days", "weeks", "months", "years"];
const COUNT_LEAD: [&str; 8] = ["in", "for", "within", "after", "about", "over", "than", "past"];

fn core(word: &str) -> (&str, &str, &str) {
    let lead_end = word.find(|c: char| c.is_alphanumeric()).unwrap_or(word.len());
    let rest = &word[lead_end..];
    let trail_start = rest
        .char_indices()
        .rev()
        .find(|(_, c)| c.is_alphanumeric())
        .map(|(i, c)| i + c.len_utf8())
        .unwrap_or(0);
    (&word[..lead_end], &rest[..trail_start], &rest[trail_start..])
}

fn ones(p: &str) -> Option<u32> {
    ONES.iter().position(|w| *w == p).map(|i| i as u32)
}

fn tens(p: &str) -> Option<u32> {
    TENS.iter().position(|w| *w == p).map(|i| (i as u32 + 2) * 10)
}

fn value(parts: &[&str]) -> Option<u32> {
    let mut i = 0;
    let mut v = 0;
    if let (Some(n @ 1..=9), Some(&"hundred")) = (parts.first().and_then(|p| ones(p)), parts.get(1)) {
        v = n * 100;
        i = 2;
    }
    if let Some(p) = parts.get(i) {
        if let Some(n) = ones(p) {
            v += n;
            i += 1;
        } else if let Some(t) = tens(p) {
            v += t;
            i += 1;
            if let Some(n @ 1..=9) = parts.get(i).and_then(|p| ones(p)) {
                v += n;
                i += 1;
            }
        }
    }
    (i == parts.len() && i > 0).then_some(v)
}

fn parts_of(core: &str) -> Option<Vec<String>> {
    let parts: Vec<String> = core.to_lowercase().split('-').map(str::to_string).collect();
    let ok = parts
        .iter()
        .all(|p| p == "hundred" || ones(p).is_some() || tens(p).is_some());
    ok.then_some(parts)
}

fn bare(word: &str) -> String {
    core(word).1.chars().filter(|c| c.is_alphanumeric()).collect::<String>().to_lowercase()
}

pub fn digits(text: &str) -> String {
    // Line breaks come from spoken formatting and must survive.
    text.split('\n').map(digits_line).collect::<Vec<_>>().join("\n")
}

fn digits_line(text: &str) -> String {
    let words: Vec<&str> = text.split_whitespace().collect();
    let mut out: Vec<String> = Vec::with_capacity(words.len());
    let mut i = 0;
    while i < words.len() {
        let mut found: Option<(u32, usize)> = None;
        let mut flat: Vec<String> = Vec::new();
        for (n, w) in words[i..].iter().take(6).enumerate() {
            let (lead, c, trail) = core(w);
            // Quotes/brackets or inner punctuation end a number phrase.
            let Some(parts) = parts_of(c).filter(|_| n == 0 || lead.is_empty()) else { break };
            flat.extend(parts);
            let refs: Vec<&str> = flat.iter().map(String::as_str).collect();
            if let Some(v) = value(&refs) {
                found = Some((v, n + 1));
            }
            if !trail.is_empty() {
                break;
            }
        }
        let Some((v, n)) = found else {
            out.push(words[i].to_string());
            i += 1;
            continue;
        };
        let last = words[i + n - 1];
        let ends_clean = core(last).2.is_empty();
        let next = words.get(i + n).map(|w| bare(w)).unwrap_or_default();
        let prev = out.last().map(|w| bare(w)).unwrap_or_default();
        let counted = ends_clean
            && UNITS.contains(&next.as_str())
            && !(v == 1 && SOFT_UNITS.contains(&next.as_str()) && !COUNT_LEAD.contains(&prev.as_str()));
        let big = ends_clean && MAGNITUDES.contains(&next.as_str());
        if big || !(counted || v >= 21) {
            out.push(words[i].to_string());
            i += 1;
            continue;
        }
        let (lead, _, _) = core(words[i]);
        out.push(format!("{lead}{v}{}", core(last).2));
        i += n;
    }
    out.join(" ")
}

#[cfg(test)]
mod tests {
    use super::digits;

    #[test]
    fn times_become_digits() {
        assert_eq!(digits("let's talk in one hour"), "let's talk in 1 hour");
        assert_eq!(digits("I'll call you in thirty minutes."), "I'll call you in 30 minutes.");
        assert_eq!(digits("it takes two and a half hours"), "it takes two and a half hours");
        assert_eq!(digits("see you in forty-five minutes, ok"), "see you in 45 minutes, ok");
        assert_eq!(digits("One hour later"), "1 hour later");
        assert_eq!(digits("at three pm"), "at 3 pm");
        assert_eq!(digits("it is two hundred fifty dollars"), "it is 250 dollars");
        assert_eq!(digits("five percent"), "5 percent");
    }

    #[test]
    fn big_and_loose_numbers_stay_words() {
        assert_eq!(digits("one billion dollars"), "one billion dollars");
        assert_eq!(digits("thirty million people"), "thirty million people");
        assert_eq!(digits("one of them is here"), "one of them is here");
        assert_eq!(digits("I have two cats"), "I have two cats");
        assert_eq!(digits("one, two, three go"), "one, two, three go");
        assert_eq!(digits("one day I will go"), "one day I will go");
        assert_eq!(digits("in one day"), "in 1 day");
        assert_eq!(digits("a hundred times"), "a hundred times");
    }

    #[test]
    fn keeps_line_breaks() {
        assert_eq!(digits("in one hour\n\n- thirty minutes"), "in 1 hour\n\n- 30 minutes");
    }

    #[test]
    fn bigger_numbers_become_digits_anywhere() {
        assert_eq!(digits("I have twenty five cats"), "I have 25 cats");
        assert_eq!(digits("we sold ninety nine."), "we sold 99.");
    }
}
