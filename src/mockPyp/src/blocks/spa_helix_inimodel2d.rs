
use anyhow::Result;

use crate::args::{Args, ArgsConfig};
use crate::web::Web;


pub const BLOCK_ID: &'static str = "sp-helix-inimodel2d";


pub fn run(_web: &Web, _args: &mut Args, _args_config: &ArgsConfig) -> Result<()> {
	Ok(())
}
