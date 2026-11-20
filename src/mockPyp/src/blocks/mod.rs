
mod tomo_rawdata;
mod tomo_preprocessing;
mod tomo_pure_preprocessing;
mod tomo_denoising_training;
mod tomo_denoising_eval;
mod tomo_denoising;
mod tomo_picking;
mod tomo_segmentation_open;
mod tomo_segmentation_closed;
mod tomo_picking_open;
mod tomo_picking_closed;
mod tomo_milo_train;
mod tomo_milo_eval;
mod tomo_particles_eval;
mod tomo_fulltilt_eval;
mod tomo_easymode_eval;
mod tomo_particles_train;
mod tomo_coarse_refinement;
mod tomo_import;
mod tomo_reliondata;
mod tomo_drgn_train;
mod tomo_drgn_eval;
mod tomo_session;
mod spa_rawdata;
mod spa_preprocessing;
mod spa_pure_preprocessing;
mod spa_prismpyp;
mod spa_picking;
mod spa_coarse_refinement;
mod spa_helix_inimodel2d;
mod spa_session;


use anyhow::{anyhow, Result};
use serde_json::json;

use crate::args::{Args, ArgsConfig};
use crate::web::Web;


/// Sidecar naming what the gain-reference previews were made from. Real pyp picks the
/// previewed movie at random and each data path can carry its own gain reference, so the
/// website needs to be told which pair it is looking at.
pub fn write_gain_check(size: u32) -> Result<()> {
	// Landscape movie against a portrait gain reference, matching the mock images: the geometry
	// is reported as incompatible until one quarter turn is applied, which is the case the
	// website's message and its predicted-correction panel both have to handle.
	let gain_check = json!({
		"movie": "mock_movie_0001.tif",
		"movieDimensions": [size, size*3/4],
		"frames": 40,
		"gain": "mock_gain.mrc",
		"gainDimensions": [size*3/4, size],
		// a real gain reference is a multiplier a few percent either side of 1
		"gainDisplayRange": [0.93, 1.08],
	});
	std::fs::write("gain_check.json", serde_json::to_string(&gain_check)?)?;
	Ok(())
}


pub fn run(web: &Web, block_id: &str, args: &mut Args, args_config: &ArgsConfig, array_element: Option<u32>) -> Result<()> {
	// NOTE: can't match on constants, so use if-else here

	if block_id == tomo_rawdata::BLOCK_ID {
		tomo_rawdata::run(web, args, args_config)
	} else if block_id == tomo_preprocessing::BLOCK_ID {
		tomo_preprocessing::run(web, args, args_config)
	} else if block_id == tomo_pure_preprocessing::BLOCK_ID {
		tomo_pure_preprocessing::run(web, args, args_config, array_element)
	} else if block_id == tomo_denoising_training::BLOCK_ID {
		tomo_denoising_training::run(web, args, args_config)
	} else if block_id == tomo_denoising_eval::BLOCK_ID {
		tomo_denoising_eval::run(web, args, args_config)
	} else if block_id == tomo_denoising::BLOCK_ID {
		tomo_denoising::run(web, args, args_config)
	} else if block_id == tomo_picking::BLOCK_ID {
		tomo_picking::run(web, args, args_config)
	} else if block_id == tomo_segmentation_open::BLOCK_ID {
		tomo_segmentation_open::run(web, args, args_config)
	} else if block_id == tomo_segmentation_closed::BLOCK_ID {
		tomo_segmentation_closed::run(web, args, args_config)
	} else if block_id == tomo_picking_open::BLOCK_ID {
		tomo_picking_open::run(web, args, args_config)
	} else if block_id == tomo_picking_closed::BLOCK_ID {
		tomo_picking_closed::run(web, args, args_config)
	} else if block_id == tomo_milo_train::BLOCK_ID {
		tomo_milo_train::run(web, args, args_config)
	} else if block_id == tomo_milo_eval::BLOCK_ID {
		tomo_milo_eval::run(web, args, args_config)
	} else if block_id == tomo_particles_train::BLOCK_ID {
		tomo_particles_train::run(web, args, args_config)
	} else if block_id == tomo_particles_eval::BLOCK_ID {
		tomo_particles_eval::run(web, args, args_config)
	} else if block_id == tomo_fulltilt_eval::BLOCK_ID {
		tomo_fulltilt_eval::run(web, args, args_config)
	} else if block_id == tomo_easymode_eval::BLOCK_ID {
		tomo_easymode_eval::run(web, args, args_config)
	} else if block_id == tomo_coarse_refinement::BLOCK_ID {
		tomo_coarse_refinement::run(web, args, args_config)
	} else if block_id == tomo_import::BLOCK_ID {
		tomo_import::run(web, args, args_config)
	} else if block_id == tomo_reliondata::BLOCK_ID {
		tomo_reliondata::run(web, args, args_config)
	} else if block_id == tomo_drgn_train::BLOCK_ID {
		tomo_drgn_train::run(web, args, args_config)
	} else if block_id == tomo_drgn_eval::BLOCK_ID {
		tomo_drgn_eval::run(web, args, args_config)

	} else if block_id == tomo_session::BLOCK_ID {
		tomo_session::run(web, args, args_config)

	} else if block_id == spa_rawdata::BLOCK_ID {
		spa_rawdata::run(web, args, args_config)
	} else if block_id == spa_preprocessing::BLOCK_ID {
		spa_preprocessing::run(web, args, args_config)
	} else if block_id == spa_pure_preprocessing::BLOCK_ID {
		spa_pure_preprocessing::run(web, args, args_config)
	} else if block_id == spa_prismpyp::BLOCK_ID {
		spa_prismpyp::run(web, args, args_config)
	} else if block_id == spa_picking::BLOCK_ID {
		spa_picking::run(web, args, args_config)
	} else if block_id == spa_coarse_refinement::BLOCK_ID {
		spa_coarse_refinement::run(web, args, args_config)

	} else if block_id == spa_helix_inimodel2d::BLOCK_ID {
		spa_helix_inimodel2d::run(web, args, args_config)

	} else if block_id == spa_session::BLOCK_ID {
		spa_session::run(web, args, args_config)

	} else {
		Err(anyhow!("unrecognized block id: {}", block_id))
	}
}
