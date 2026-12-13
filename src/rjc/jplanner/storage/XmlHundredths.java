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

package rjc.jplanner.storage;

import java.util.regex.Pattern;

/*************************************************************************************************/
/******************** Reads and writes persisted decimal values stored as hundredths *************/
/*************************************************************************************************/

record XmlHundredths( int value, boolean rounded )
{
  private static final Pattern DECIMAL = Pattern.compile( "[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)" ); // plain decimal syntax

  /******************************************** parse ********************************************/
  static XmlHundredths parse( String saved, int maximum, String label )
  {
    // validate the original magnitude before rounding directly from its decimal digits
    String text = saved == null ? "" : saved.trim();
    if ( !DECIMAL.matcher( text ).matches() )
      throw new IllegalArgumentException( label + " must be a plain decimal number" );

    int point = text.indexOf( '.' );
    int end = point < 0 ? text.length() : point;
    int start = text.charAt( 0 ) == '+' || text.charAt( 0 ) == '-' ? 1 : 0;
    int whole = 0;
    for ( int i = start; i < end; i++ )
    {
      whole = whole * 10 + text.charAt( i ) - '0';
      if ( whole > maximum / 100 )
        throw outOfRange( maximum, label );
    }

    int fraction = point < 0 ? text.length() : point + 1;
    int hundredths = whole * 100;
    if ( fraction < text.length() )
      hundredths += 10 * ( text.charAt( fraction ) - '0' );
    if ( fraction + 1 < text.length() )
      hundredths += text.charAt( fraction + 1 ) - '0';

    boolean extra = false;
    for ( int i = fraction + 2; i < text.length(); i++ )
      if ( text.charAt( i ) != '0' )
      {
        extra = true;
        break;
      }

    if ( hundredths > maximum || hundredths == maximum && extra
        || text.charAt( 0 ) == '-' && ( hundredths != 0 || extra ) )
      throw outOfRange( maximum, label );

    if ( extra && text.charAt( fraction + 2 ) >= '5' )
      hundredths++;
    return new XmlHundredths( hundredths, extra );
  }

  /****************************************** outOfRange ******************************************/
  private static IllegalArgumentException outOfRange( int maximum, String label )
  {
    // use the same bounds in every range diagnostic
    return new IllegalArgumentException( label + " must be between 0 and " + format( maximum ) );
  }

  /******************************************* format ********************************************/
  static String format( int hundredths )
  {
    // write the stored digits directly and omit insignificant trailing zeroes
    int whole = hundredths / 100;
    int fraction = hundredths % 100;
    if ( fraction == 0 )
      return Integer.toString( whole );

    String decimal = whole + "." + fraction / 10;
    return fraction % 10 == 0 ? decimal : decimal + fraction % 10;
  }
}
