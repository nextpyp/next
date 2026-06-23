
use std::fs;

use anyhow::{Context, Result};

use crate::info;
use crate::args::{Args, ArgsConfig};
use crate::metadata::{Ctf, Micrograph};
use crate::rand::{sample_avgrot, sample_ctf, sample_xf};
use crate::single_particle;
use crate::single_particle::images::DEFAULT_NOISE;
use crate::single_particle::PreprocessingArgs;
use crate::web::Web;


pub const BLOCK_ID: &'static str = "sp-prismpyp";


pub fn run(web: &Web, args: &mut Args, args_config: &ArgsConfig) -> Result<()> {

	let pp_args = PreprocessingArgs::from(args, args_config, BLOCK_ID)?;

	web.write_parameters(&args, &args_config)?;

	fs::create_dir_all("webp")
		.context("Failed to create webp dir")?;
	fs::create_dir_all("log")
		.context("Failed to create log dir")?;
	fs::create_dir_all("train/real")
		.context("Failed to create train/real dir")?;
	fs::create_dir_all("train/fft")
		.context("Failed to create train/fft dir")?;

	for micrograph_i in 0 .. pp_args.num_micrographs {
		let micrograph_id = format!("micrograph_{}", micrograph_i);

		let micrograph = Micrograph {
			micrograph_id,
			ctf: Some(sample_ctf(Ctf::from_spa_preprocessing(&pp_args))),
			xf: Some(sample_xf(fastrand::usize(4..=8))),
			avgrot: Some(sample_avgrot(fastrand::usize(4..=8))),
			particles: None
		};

		single_particle::images::micrograph(BLOCK_ID, &micrograph, micrograph_i, &pp_args, &DEFAULT_NOISE)
			.save(web, format!("webp/{}.webp", &micrograph.micrograph_id))?;

		let log_path = format!("log/{}.log", &micrograph.micrograph_id);
		fs::write(&log_path, format!("Things happened for micrograph {}", &micrograph.micrograph_id))
			.context(format!("Failed to write log file: {}", &log_path))?;
		info!(web, "Wrote log file: {}", &log_path);

		web.write_micrograph(&micrograph)?;
	}

	Ok(())
}
