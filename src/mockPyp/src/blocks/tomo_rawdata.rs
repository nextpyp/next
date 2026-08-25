
use anyhow::Result;

use crate::args::{Args, ArgsConfig};
use crate::blocks::write_gain_check;
use crate::tomography;
use crate::tomography::images::DEFAULT_NOISE;
use crate::web::Web;


pub const BLOCK_ID: &'static str = "tomo-rawdata";


pub fn run(web: &Web, args: &mut Args, _args_config: &ArgsConfig) -> Result<()> {

	// get args
	let size = args.get_mock(BLOCK_ID, "image_size")
		.into_u32()?
		.or(512)
		.value();

	// generate the gain-corrected image
	tomography::images::gain_corrected(BLOCK_ID, size, &DEFAULT_NOISE)
		.save(web, "gain_corrected.webp")?;

	// the website's gain-reference orientation check compares these two against each other
	tomography::images::frame_average(BLOCK_ID, size, &DEFAULT_NOISE)
		.save(web, "frame_average.webp")?;
	tomography::images::gain_reference(BLOCK_ID, size, &DEFAULT_NOISE)
		.save(web, "gain_reference.webp")?;

	write_gain_check(size)?;

	Ok(())
}
