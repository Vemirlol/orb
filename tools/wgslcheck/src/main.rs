use std::{env, fs, process};

fn main() {
    let args: Vec<String> = env::args().collect();
    if args.len() < 3 {
        eprintln!("usage: wgslcheck <horizon-prelude.wgsl> <shader.wgsl>...");
        process::exit(2);
    }
    let prelude = fs::read_to_string(&args[1]).expect("read Horizon shader prelude");
    let mut failed = false;
    for path in &args[2..] {
        let shader = fs::read_to_string(path).unwrap_or_else(|e| {
            eprintln!("{path}: {e}");
            process::exit(2);
        });
        let source = format!("{prelude}\n\n{shader}");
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
