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

package rjc.jplanner.plan;

import java.util.Objects;

/*************************************************************************************************/
/********************************** Quantity of time with units **********************************/
/*************************************************************************************************/

public class TimeSpan
{
  private int  m_quantity; // whole seconds for S, hundredths of a period for other units
  private Unit m_unit;     // type of periods (first letter shown in string version)

  public enum Unit // duration units with their single-character abbreviations
  {
    SECONDS( 'S' ), MINUTES( 'M' ), HOURS( 'H' ), DAYS( 'd' ), WEEKS( 'w' ), MONTHS( 'm' ), YEARS( 'y' );

    private final char abbreviation;

    Unit( char letter )
    {
      abbreviation = letter;
    }

    public char abbreviation()
    {
      return abbreviation;
    }

    public static Unit fromChar( char ch )
    {
      for ( Unit unit : values() )
        if ( unit.abbreviation == ch )
          return unit;
      return null;
    }
  }

  /**************************************** constructor ******************************************/
  public TimeSpan()
  {
    // construct default time-span (one day)
    m_quantity = 100;
    m_unit = Unit.DAYS;
  }

  /**************************************** constructor ******************************************/
  public TimeSpan( String str )
  {
    // construct time-span from string, start with default
    this();

    // if string is null, don't do anything more
    if ( str == null )
      return;

    // if string with white-spaces removed is zero length, don't do anything more
    str = str.replaceAll( "\\s+", "" );
    if ( str.isEmpty() )
      return;

    // set units if last character matches units first character
    char lastchr = str.charAt( str.length() - 1 );
    Unit units = Unit.fromChar( lastchr );
    if ( units != null )
    {
      m_unit = units;
      str = str.substring( 0, str.length() - 1 );
    }

    // retain the historical binary rounding for permissive editor and legacy duration input
    double number = Double.parseDouble( "0" + str );
    double quantity = Math.rint( m_unit == Unit.SECONDS ? number : number * 100.0 );
    if ( !Double.isFinite( quantity ) || quantity < 0 )
      throw new IllegalArgumentException( "Time-span must be finite and non-negative" );
    if ( quantity > Integer.MAX_VALUE )
      throw new IllegalArgumentException( "Time-span is too large" );
    m_quantity = (int) quantity;
  }

  /**************************************** constructor ******************************************/
  private TimeSpan( int quantity, Unit unit )
  {
    // store an already scaled, non-negative quantity
    m_unit = Objects.requireNonNull( unit, "time-span unit" );
    if ( quantity < 0 )
      throw new IllegalArgumentException( "Time-span must be non-negative" );
    m_quantity = quantity;
  }

  /****************************************** ofQuantity *****************************************/
  public static TimeSpan ofQuantity( int quantity, Unit unit )
  {
    // construct from whole seconds or hundredths of another unit
    return new TimeSpan( quantity, unit );
  }

  /******************************************** parse ********************************************/
  public static TimeSpan parse( Object value )
  {
    // blank text and None represent an absent value, including when pasting table cells
    if ( value == null )
      return null;
    if ( value instanceof String text )
    {
      text = text.replaceAll( "\\s+", "" );
      if ( text.isEmpty() || text.equalsIgnoreCase( "None" ) )
        return null;

      // require a number and a recognised unit rather than interpreting an unknown suffix
      if ( !text.matches( "(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)[SMHdwmy]" ) )
        throw new IllegalArgumentException( "Enter a time-span such as 15M or 1H, or None" );
      // inspect decimal digits before rounding can hide excess precision; trailing zeros are harmless
      int unitIndex = text.length() - 1;
      Unit unit = Unit.fromChar( text.charAt( unitIndex ) );
      int decimals = unit == Unit.SECONDS ? 0 : 2;
      int point = text.indexOf( '.' );
      int wholeEnd = point < 0 ? unitIndex : point;
      int fractionStart = point < 0 ? unitIndex : point + 1;
      int fractionEnd = Math.min( fractionStart + decimals, unitIndex );
      for ( int index = fractionEnd; index < unitIndex; index++ )
        if ( text.charAt( index ) != '0' )
          throw new IllegalArgumentException( "Use whole seconds or at most two decimal places for other units" );

      // validated decimals convert exactly, including the largest supported quantities
      try
      {
        int whole = wholeEnd == 0 ? 0 : Integer.parseInt( text, 0, wholeEnd, 10 );
        if ( decimals == 0 )
          return ofQuantity( whole, unit );

        int hundredths = 0;
        if ( fractionStart < fractionEnd )
        {
          hundredths = Integer.parseInt( text, fractionStart, fractionEnd, 10 );
          if ( fractionEnd - fractionStart == 1 )
            hundredths *= 10;
        }
        return ofQuantity( Math.addExact( Math.multiplyExact( whole, 100 ), hundredths ), unit );
      }
      catch ( NumberFormatException | ArithmeticException exception )
      {
        throw new IllegalArgumentException( "Time-span is too large", exception );
      }
    }

    if ( value instanceof TimeSpan span )
      return copyOf( span );
    throw new IllegalArgumentException( "Value must be a time-span or None" );
  }

  /******************************************* copyOf ********************************************/
  public static TimeSpan copyOf( TimeSpan span )
  {
    // copy mutable values so edits cannot change other tasks, defaults or saved undo values
    return span == null ? null : new TimeSpan( span.m_quantity, span.m_unit );
  }

  /**************************************** toStringLong *****************************************/
  public String toStringLong()
  {
    // return string version of time-span, e.g. "1 Month" or "6 Seconds"
    var units = m_unit.name().charAt( 0 ) + m_unit.name().substring( 1 ).toLowerCase();
    if ( m_quantity == ( m_unit == Unit.SECONDS ? 1 : 100 ) )
      units = units.substring( 0, units.length() - 1 ); // singular form if number is 1
    return numberString() + " " + units;
  }

  /****************************************** toString *******************************************/
  @Override
  public String toString()
  {
    // return short string version of time-span, e.g. "1.23 d" or "1 S"
    return numberString() + " " + m_unit.abbreviation();
  }

  /****************************************** numberString ***************************************/
  private String numberString()
  {
    // format the stored whole seconds or split the hundredths into whole and fractional parts
    if ( m_unit == Unit.SECONDS )
      return Integer.toString( m_quantity );

    int whole = m_quantity / 100;
    int frac = m_quantity % 100;

    // build string manually
    StringBuilder sb = new StringBuilder( 8 );
    sb.append( whole );

    if ( frac != 0 )
    {
      sb.append( '.' );
      sb.append( frac / 10 );
      if ( frac % 10 != 0 )
        sb.append( frac % 10 );
    }

    return sb.toString();
  }

  /******************************************* getUnit *******************************************/
  public Unit getUnit()
  {
    // return time-span units
    return m_unit;
  }

  /******************************************* setUnit *******************************************/
  public void setUnit( Unit units )
  {
    // keep the number of periods when changing units, with ties to even for whole seconds
    Objects.requireNonNull( units, "time-span unit" );
    if ( m_unit == Unit.SECONDS && units != Unit.SECONDS )
    {
      if ( m_quantity > Integer.MAX_VALUE / 100 )
        throw new IllegalArgumentException( "Time-span is too large" );
      m_quantity *= 100;
    }
    else if ( m_unit != Unit.SECONDS && units == Unit.SECONDS )
    {
      int seconds = m_quantity / 100;
      int remainder = m_quantity % 100;
      if ( remainder > 50 || ( remainder == 50 && seconds % 2 != 0 ) )
        seconds++;
      m_quantity = seconds;
    }
    m_unit = units;
  }

  /***************************************** getQuantity *****************************************/
  public int getQuantity()
  {
    // return whole seconds for S or hundredths of a period for other units
    return m_quantity;
  }

  /******************************************* equals ********************************************/
  @Override
  public boolean equals( Object other )
  {
    // return true if this time-span and other time-span are same
    if ( other instanceof TimeSpan ts )
      return m_unit == ts.m_unit && m_quantity == ts.m_quantity;

    return false;
  }

}
