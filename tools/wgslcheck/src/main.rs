use std::{env, fs, process};

fn own_pass(shader: &str, own: &str) -> String {
    let mut out = String::with_capacity(shader.len() + own.len());
    let ship = own.contains("// [uses the mothership]");
    let mut skip = false;
    for line in shader.lines() {
        if line.starts_with("@fragment") { break; }
        if line.starts_with("// [lasers pass only]") || (!ship && line.starts_with("// [mothership]")) {
            skip = true;
        }
        if !skip {
            out.push_str(line);
            out.push('\n');
        }
        if line.starts_with("// [end lasers pass only]") || line.starts_with("// [end mothership]") {
            skip = false;
        }
    }
    out.push_str(own);
    out
}

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 4 {
        eprintln!("usage: wgslcheck <horizon-prelude.wgsl> <strike-common.wgsl> <shader.wgsl>...");
        process::exit(2);
    }
    let prelude = fs::read_to_string(&args[1]).expect("read original Horizon WGSL prelude");
    let common = fs::read_to_string(&args[2]).expect("read original strike common shader");
    let mut failed = false;
    for path in &args[3..] {
        let own = fs::read_to_string(path).unwrap_or_else(|e| {
            eprintln!("{path}: {e}");
            process::exit(2);
        });
        let combined = if path.ends_with("/strike.wgsl") {
            common.clone()
        } else {
            own_pass(&common, &own)
        };
        let source = format!("{prelude}\n\n{combined}");
        let module = match naga::front::wgsl::parse_str(&source) {
            Ok(module) => module,
            Err(error) => {
                eprintln!("WGSL PARSE FAILED: {path}\n{}", error.emit_to_string(&source));
                failed = true;
                continue;
            }
        };
        match naga::valid::Validator::new(
            naga::valid::ValidationFlags::all(),
            naga::valid::Capabilities::all(),
        ).validate(&module) {
            Ok(_) => println!("WGSL OK: {path}"),
            Err(error) => {
                eprintln!("WGSL VALIDATION FAILED: {path}\n{}", error.emit_to_string(&source));
                failed = true;
            }
        }
    }
    if failed { process::exit(1); }
}
