/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.gui;

import javafx.geometry.Rectangle2D;
import javafx.scene.canvas.GraphicsContext;
import rjc.table.view.Colours;
import rjc.table.view.cell.CellDrawer;

/*************************************************************************************************/
/*********************** Boxed expand and collapse control for table cells ***********************/
/*************************************************************************************************/

public final class CollapseBox
{
  public static final double  CONTROL_WIDTH = 16.0; // logical pixels reserved before the cell text
  private static final double BOX_SIZE      = 11.0; // logical pixels across the box

  /***************************************** constructor *****************************************/
  private CollapseBox()
  {
    // provide shared box geometry and drawing through the static methods
  }

  /****************************************** getBounds ******************************************/
  public static Rectangle2D getBounds( CellDrawer cell, double zoom )
  {
    // centre the box vertically in the space reserved before the cell text
    double size = Math.floor( Math.min( BOX_SIZE * zoom, cell.h - 4.0 * zoom ) );
    if ( size < 3.0 )
      return null;

    double left = cell.x + cell.getZoomTextInsets().getLeft() - CONTROL_WIDTH * zoom;
    return new Rectangle2D( Math.floor( left ), Math.floor( cell.y + ( cell.h - size ) / 2.0 ), size, size );
  }

  /******************************************** draw *********************************************/
  public static void draw( GraphicsContext gc, Rectangle2D box, boolean collapsed )
  {
    // draw the box and minus sign on pixel centres, then add the vertical line when collapsed
    gc.setStroke( Colours.CELL_BORDER.darker() );
    gc.setLineWidth( 1.0 );
    gc.strokeRect( box.getMinX() + 0.5, box.getMinY() + 0.5, box.getWidth() - 1.0, box.getHeight() - 1.0 );

    double middleX = Math.floor( box.getMinX() + box.getWidth() / 2.0 ) + 0.5;
    double middleY = Math.floor( box.getMinY() + box.getHeight() / 2.0 ) + 0.5;
    double inset = Math.max( 2.0, Math.floor( box.getWidth() / 4.0 ) );
    gc.strokeLine( box.getMinX() + inset + 0.5, middleY, box.getMaxX() - inset - 0.5, middleY );
    if ( collapsed )
      gc.strokeLine( middleX, box.getMinY() + inset + 0.5, middleX, box.getMaxY() - inset - 0.5 );
  }
}
