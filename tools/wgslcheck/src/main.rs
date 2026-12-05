use std::{env, fs, path::PathBuf, process};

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
    let mut args: Vec<String> = env::args().collect();
    let mut glsl_out: Option<PathBuf> = None;
    if args.get(1).map(String::as_str) == Some("--glsl-out") {
        if args.len() < 6 {
            eprintln!("usage: wgslcheck [--glsl-out DIR] <horizon-prelude.wgsl> <strike-common.wgsl> <shader.wgsl>...");
            process::exit(2);
        }
        glsl_out = Some(PathBuf::from(args.remove(2)));
        args.remove(1);
    }
    if args.len() < 4 {
        eprintln!("usage: wgslcheck [--glsl-out DIR] <horizon-prelude.wgsl> <strike-common.wgsl> <shader.wgsl>...");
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
            Ok(info) => {
                println!("WGSL OK: {path}");
                if path.ends_with("/crystalbloom.wgsl") {
                    if let Some(dir) = &glsl_out {
                        if let Err(error) = write_glsl_pair(dir, &module, &info) {
                            eprintln!("GLSL 430 OUTPUT FAILED: {path}: {error}");
                            failed = true;
                        }
                        let compat_source = source
                            .replace(
                                "@group(0) @binding(5) var<storage, read> mod_data: array<u32>;",
                                "@group(0) @binding(5) var mod_data: texture_1d<u32>;",
                            )
                            .replace("arrayLength(&mod_data)", "textureDimensions(mod_data)")
                            .replace(
                                "mod_data[min(i, textureDimensions(mod_data) - 1u)]",
                                "textureLoad(mod_data, i32(min(i, textureDimensions(mod_data) - 1u)), 0).r",
                            )
                            .replace(
                                "mod_data[n - 1u]",
                                "textureLoad(mod_data, i32(n - 1u), 0).r",
                            )
                            .replace(
                                "mod_data[n - 1u - TUNE_SLOTS + slot]",
                                "textureLoad(mod_data, i32(n - 1u - TUNE_SLOTS + slot), 0).r",
                            )
                            .replace(
                                "mod_data[i]",
                                "textureLoad(mod_data, i32(i), 0).r",
                            );
                        match naga::front::wgsl::parse_str(&compat_source) {
                            Ok(compat_module) => match naga::valid::Validator::new(
                                naga::valid::ValidationFlags::all(),
                                naga::valid::Capabilities::all(),
                            ).validate(&compat_module) {
                                Ok(compat_info) => {
                                    if let Err(error) = write_glsl_compat_pair(dir, &compat_module, &compat_info) {
                                        eprintln!("GLSL 150 COMPAT OUTPUT FAILED: {path}: {error}");
                                        failed = true;
                                    }
                                }
                                Err(error) => {
                                    eprintln!("GLSL 150 COMPAT VALIDATION FAILED: {path}\n{}", error.emit_to_string(&compat_source));
                                    failed = true;
                                }
                            },
                            Err(error) => {
                                eprintln!("GLSL 150 COMPAT PARSE FAILED: {path}\n{}", error.emit_to_string(&compat_source));
                                failed = true;
                            }
                        }
                    }
                }
            },
            Err(error) => {
                eprintln!("WGSL VALIDATION FAILED: {path}\n{}", error.emit_to_string(&source));
                failed = true;
            }
        }
    }
    if failed { process::exit(1); }
}


fn write_glsl_pair(
    dir: &std::path::Path,
    module: &naga::Module,
    info: &naga::valid::ModuleInfo,
) -> Result<(), Box<dyn std::error::Error>> {
    use naga::back::glsl::{Options, PipelineOptions, Version, Writer, WriterFlags};
    use naga::proc::BoundsCheckPolicies;
    use naga::ShaderStage;

    fs::create_dir_all(dir)?;
    let options = Options {
        version: Version::Desktop(430),
        writer_flags: WriterFlags::empty(),
        binding_map: Default::default(),
        zero_initialize_workgroup_memory: true,
    };
    for (stage, entry, extension) in [
        (ShaderStage::Vertex, "horizon_mod_post_vertex", "vert"),
        (ShaderStage::Fragment, "fs_main", "frag"),
    ] {
        let pipeline = PipelineOptions {
            shader_stage: stage,
            entry_point: entry.to_string(),
            multiview: None,
        };
        let mut source = String::new();
        let mut writer = Writer::new(
            &mut source,
            module,
            info,
            &options,
            &pipeline,
            BoundsCheckPolicies::default(),
        )?;
        writer.write()?;
        fs::write(dir.join(format!("crystalbloom.{extension}")), source)?;
    }
    Ok(())
}


fn write_glsl_compat_pair(
    dir: &std::path::Path,
    module: &naga::Module,
    info: &naga::valid::ModuleInfo,
) -> Result<(), Box<dyn std::error::Error>> {
    use naga::back::glsl::{Options, PipelineOptions, Version, Writer, WriterFlags};
    use naga::proc::BoundsCheckPolicies;
    use naga::ShaderStage;

    let options = Options {
        version: Version::Desktop(150),
        writer_flags: WriterFlags::empty(),
        binding_map: Default::default(),
        zero_initialize_workgroup_memory: true,
    };
    for (stage, entry, extension) in [
        (ShaderStage::Vertex, "horizon_mod_post_vertex", "vert"),
        (ShaderStage::Fragment, "fs_main", "frag"),
    ] {
        let pipeline = PipelineOptions {
            shader_stage: stage,
            entry_point: entry.to_string(),
            multiview: None,
        };
        let mut source = String::new();
        let mut writer = Writer::new(
            &mut source,
            module,
            info,
            &options,
            &pipeline,
            BoundsCheckPolicies::default(),
        )?;
        writer.write()?;
        fs::write(dir.join(format!("crystalbloom_compat.{extension}")), source)?;
    }
    Ok(())
}
